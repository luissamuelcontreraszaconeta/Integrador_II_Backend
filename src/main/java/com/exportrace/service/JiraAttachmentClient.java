package com.exportrace.service;

import com.exportrace.config.JiraProperties;
import com.exportrace.entity.enums.JiraSyncStatus;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Cliente oficial de adjuntos para Jira Service Management Cloud REST API (Bloque A5 / OBS-RC4-03).
 *
 * Implementa el flujo oficial de 2 pasos:
 *   1. POST /rest/servicedeskapi/servicedesk/{serviceDeskId}/attachTemporaryFile (multipart/form-data)
 *   2. POST /rest/servicedeskapi/request/{issueIdOrKey}/attachment (JSON con public: true|false)
 *
 * Incluye consulta previa de idempotencia (GET /rest/servicedeskapi/request/{issueIdOrKey}/attachment)
 * para evitar adjuntos duplicados en reintentos tras timeouts.
 * Nunca expone credenciales ni tokens en logs, excepciones ni respuestas.
 */
@Service
public class JiraAttachmentClient {

    private static final Logger log = LoggerFactory.getLogger(JiraAttachmentClient.class);
    private static final Pattern AUTH_HEADER_REDACTION_PATTERN =
            Pattern.compile("(?i)(Basic|Bearer)\\s+[A-Za-z0-9._~+/=-]+");

    private final JiraProperties jiraProperties;
    private final ObjectMapper objectMapper;
    private JiraIncidentService.JiraAuthHeaderProvider authHeaderProvider;
    private RestClient customRestClient;

    @Autowired
    public JiraAttachmentClient(JiraProperties jiraProperties, ObjectMapper objectMapper) {
        this.jiraProperties = jiraProperties;
        this.objectMapper = objectMapper;
        this.authHeaderProvider = this::buildHttpBasicAuthHeader;
    }

    public void setRestClientForTesting(RestClient restClient) {
        this.customRestClient = restClient;
    }

    public void setAuthHeaderProvider(JiraIncidentService.JiraAuthHeaderProvider authHeaderProvider) {
        this.authHeaderProvider = Objects.requireNonNull(authHeaderProvider);
    }

    protected RestClient getRestClient() {
        if (this.customRestClient != null) {
            return this.customRestClient;
        }
        int connectSec = Math.max(1, jiraProperties.getConnectTimeoutSeconds());
        int readSec = Math.max(1, jiraProperties.getReadTimeoutSeconds());
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofSeconds(connectSec));
        requestFactory.setReadTimeout(Duration.ofSeconds(readSec));
        return RestClient.builder().requestFactory(requestFactory).build();
    }

    private String buildHttpBasicAuthHeader() {
        String email = jiraProperties.getAccountEmail() != null ? jiraProperties.getAccountEmail().trim() : "";
        String token = jiraProperties.getApiToken() != null ? jiraProperties.getApiToken().trim() : "";
        String encoded = Base64.getEncoder().encodeToString((email + ":" + token).getBytes(StandardCharsets.UTF_8));
        return "Basic " + encoded;
    }

    /**
     * Consulta los adjuntos ya presentes en el Customer Request de JSM para evitar duplicados en reintentos.
     * GET /rest/servicedeskapi/request/{issueIdOrKey}/attachment
     */
    public Optional<ExistingJiraAttachment> findExistingAttachment(
            String issueIdOrKey,
            String originalFilename,
            Long expectedSize) {

        if (!isConfigured() || isBlank(issueIdOrKey) || isBlank(originalFilename)) {
            return Optional.empty();
        }

        String baseUrl = normalizeBaseUrl(jiraProperties.getBaseUrl());
        URI uri = UriComponentsBuilder.fromHttpUrl(baseUrl)
                .path("/rest/servicedeskapi/request/{issueIdOrKey}/attachment")
                .buildAndExpand(issueIdOrKey.trim())
                .toUri();

        try {
            String body = getRestClient().get()
                    .uri(uri)
                    .header(HttpHeaders.AUTHORIZATION, authHeaderProvider.getAuthorizationHeader())
                    .header(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
                    .header("X-ExperimentalApi", "opt-in")
                    .retrieve()
                    .body(String.class);

            JsonNode root = objectMapper.readTree(body != null ? body : "{}");
            JsonNode values = root.path("values");
            if (!values.isArray()) {
                return Optional.empty();
            }

            String targetName = originalFilename.trim();
            for (JsonNode item : values) {
                String filename = item.path("filename").asText("").trim();
                long size = item.path("size").asLong(-1L);
                String id = item.path("id").asText("").trim();
                if (filename.equalsIgnoreCase(targetName)
                        && (expectedSize == null || size < 0 || size == expectedSize)) {
                    if (!id.isEmpty()) {
                        return Optional.of(new ExistingJiraAttachment(id, filename, size));
                    }
                    String selfLink = item.path("_links").path("jiraRest").asText("").trim();
                    String fallbackId = !selfLink.isEmpty() ? selfLink : "JSM-EXISTING-" + filename;
                    return Optional.of(new ExistingJiraAttachment(fallbackId, filename, size));
                }
            }
            return Optional.empty();
        } catch (Exception ex) {
            log.debug("[JiraAttachmentClient] Consulta previa de adjuntos omitida para {}: {}",
                    issueIdOrKey, sanitizeErrorMessage(ex.getMessage()));
            return Optional.empty();
        }
    }

    /**
     * Ejecuta el flujo oficial de 2 pasos de Jira Service Management:
     * Paso 1: POST /rest/servicedeskapi/servicedesk/{serviceDeskId}/attachTemporaryFile
     * Paso 2: POST /rest/servicedeskapi/request/{issueIdOrKey}/attachment
     */
    public AttachmentSyncOutcome attachFileToCustomerRequest(
            String issueIdOrKey,
            byte[] fileBytes,
            String originalFilename,
            String mimeType,
            boolean isPublic,
            String ticketCode,
            String sha256) {

        if (!jiraProperties.isEnabled()) {
            return AttachmentSyncOutcome.failed(JiraSyncStatus.PENDING, "Integración Jira deshabilitada.");
        }
        if (!isConfigured()) {
            return AttachmentSyncOutcome.failed(JiraSyncStatus.ERROR,
                    "Configuración de Jira incompleta (verifique JIRA_BASE_URL, JIRA_SERVICE_DESK_ID y credenciales).");
        }
        if (isBlank(issueIdOrKey) || fileBytes == null || fileBytes.length == 0) {
            return AttachmentSyncOutcome.failed(JiraSyncStatus.ERROR,
                    "Parámetros inválidos para adjuntar archivo en Jira Service Management.");
        }

        String baseUrl = normalizeBaseUrl(jiraProperties.getBaseUrl());
        String serviceDeskId = jiraProperties.getServiceDeskId().trim();
        String safeFilename = !isBlank(originalFilename) ? originalFilename.trim() : "evidencia-exportrace.bin";
        String safeMime = !isBlank(mimeType) ? mimeType.trim() : MediaType.APPLICATION_OCTET_STREAM_VALUE;

        // Paso 1: attachTemporaryFile
        String tempAttachmentId;
        try {
            URI tempUri = UriComponentsBuilder.fromHttpUrl(baseUrl)
                    .path("/rest/servicedeskapi/servicedesk/{serviceDeskId}/attachTemporaryFile")
                    .buildAndExpand(serviceDeskId)
                    .toUri();

            ByteArrayResource namedResource = new ByteArrayResource(fileBytes) {
                @Override
                public String getFilename() {
                    return safeFilename;
                }
            };

            MultiValueMap<String, Object> multipartBody = new LinkedMultiValueMap<>();
            HttpHeaders partHeaders = new HttpHeaders();
            try {
                partHeaders.setContentType(MediaType.parseMediaType(safeMime));
            } catch (Exception ignored) {
                partHeaders.setContentType(MediaType.APPLICATION_OCTET_STREAM);
            }
            multipartBody.add("file", new HttpEntity<>(namedResource, partHeaders));

            String step1Response = getRestClient().post()
                    .uri(tempUri)
                    .header(HttpHeaders.AUTHORIZATION, authHeaderProvider.getAuthorizationHeader())
                    .header("X-Atlassian-Token", "no-check")
                    .header("X-ExperimentalApi", "opt-in")
                    .header(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
                    .contentType(MediaType.MULTIPART_FORM_DATA)
                    .body(multipartBody)
                    .retrieve()
                    .body(String.class);

            JsonNode step1Root = objectMapper.readTree(step1Response != null ? step1Response : "{}");
            tempAttachmentId = extractTemporaryAttachmentId(step1Root);
            if (isBlank(tempAttachmentId)) {
                return AttachmentSyncOutcome.failed(JiraSyncStatus.ERROR,
                        "Jira Service Management no devolvió temporaryAttachmentId en attachTemporaryFile.");
            }
        } catch (RestClientResponseException ex) {
            return classifyRestError(ex, "carga temporal de evidencia en Jira (attachTemporaryFile)");
        } catch (RestClientException ex) {
            return AttachmentSyncOutcome.failed(JiraSyncStatus.RETRY_PENDING,
                    sanitizeErrorMessage("Error de red/timeout en attachTemporaryFile de Jira: " + ex.getMessage()));
        } catch (Exception ex) {
            return AttachmentSyncOutcome.failed(JiraSyncStatus.ERROR,
                    sanitizeErrorMessage("Error procesando respuesta de attachTemporaryFile: " + ex.getMessage()));
        }

        // Paso 2: asociar archivo temporal al Customer Request con visibilidad controlada (public: true|false)
        try {
            URI attachUri = UriComponentsBuilder.fromHttpUrl(baseUrl)
                    .path("/rest/servicedeskapi/request/{issueIdOrKey}/attachment")
                    .buildAndExpand(issueIdOrKey.trim())
                    .toUri();

            String shortSha = (sha256 != null && sha256.length() >= 12) ? sha256.substring(0, 12) : "N/A";
            String visibilityTag = isPublic ? "Evidencia" : "Evidencia interna restringida";
            String commentBody = String.format("%s adjunta desde ExporTrace [%s | %s | SHA-256: %s...]",
                    visibilityTag,
                    ticketCode != null ? ticketCode : issueIdOrKey,
                    safeFilename,
                    shortSha);

            Map<String, Object> attachPayload = new LinkedHashMap<>();
            attachPayload.put("temporaryAttachmentIds", List.of(tempAttachmentId));
            attachPayload.put("public", isPublic);
            attachPayload.put("additionalComment", Map.of("body", commentBody));

            String step2Response = getRestClient().post()
                    .uri(attachUri)
                    .header(HttpHeaders.AUTHORIZATION, authHeaderProvider.getAuthorizationHeader())
                    .header("X-ExperimentalApi", "opt-in")
                    .header(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(attachPayload)
                    .retrieve()
                    .body(String.class);

            JsonNode step2Root = objectMapper.readTree(step2Response != null ? step2Response : "{}");
            String jiraAttachmentId = extractFinalAttachmentId(step2Root);
            Long remoteSize = extractFinalAttachmentSize(step2Root);
            if (isBlank(jiraAttachmentId)) {
                jiraAttachmentId = "JSM-TMP-" + tempAttachmentId;
            }
            return AttachmentSyncOutcome.synced(tempAttachmentId, jiraAttachmentId, remoteSize);

        } catch (RestClientResponseException ex) {
            return classifyRestError(ex, "asociación de evidencia al ticket Jira (" + issueIdOrKey + ")");
        } catch (RestClientException ex) {
            return AttachmentSyncOutcome.failed(JiraSyncStatus.RETRY_PENDING,
                    sanitizeErrorMessage("Error de red/timeout al asociar evidencia al ticket Jira: " + ex.getMessage()));
        } catch (Exception ex) {
            return AttachmentSyncOutcome.failed(JiraSyncStatus.ERROR,
                    sanitizeErrorMessage("Error procesando respuesta de asociación de evidencia en Jira: " + ex.getMessage()));
        }
    }

    private String extractTemporaryAttachmentId(JsonNode root) {
        JsonNode arr = root.path("temporaryAttachments");
        if (arr.isArray() && !arr.isEmpty()) {
            String id = arr.get(0).path("temporaryAttachmentId").asText("").trim();
            if (!id.isEmpty()) {
                return id;
            }
        }
        return root.path("temporaryAttachmentId").asText("").trim();
    }

    private String extractFinalAttachmentId(JsonNode root) {
        JsonNode attachments = root.path("attachments");
        if (attachments.isArray() && !attachments.isEmpty()) {
            return firstNonBlank(
                    attachments.get(0).path("id").asText("").trim(),
                    attachments.get(0).path("attachmentId").asText("").trim()
            );
        }
        JsonNode values = attachments.path("values");
        if (values.isArray() && !values.isEmpty()) {
            return firstNonBlank(
                    values.get(0).path("id").asText("").trim(),
                    values.get(0).path("attachmentId").asText("").trim()
            );
        }
        return root.path("id").asText("").trim();
    }

    private Long extractFinalAttachmentSize(JsonNode root) {
        JsonNode attachments = root.path("attachments");
        if (attachments.isArray() && !attachments.isEmpty() && attachments.get(0).has("size")) {
            return attachments.get(0).path("size").asLong();
        }
        JsonNode values = attachments.path("values");
        if (values.isArray() && !values.isEmpty() && values.get(0).has("size")) {
            return values.get(0).path("size").asLong();
        }
        return null;
    }

    private AttachmentSyncOutcome classifyRestError(RestClientResponseException ex, String context) {
        HttpStatusCode code = ex.getStatusCode();
        int raw = code.value();
        if (raw == 429 || raw == 502 || raw == 503 || raw == 504 || code.is5xxServerError()) {
            return AttachmentSyncOutcome.failed(
                    JiraSyncStatus.RETRY_PENDING,
                    sanitizeErrorMessage("HTTP " + raw + " indisponibilidad temporal en " + context + ".")
            );
        }
        if (raw == 401 || raw == 403) {
            return AttachmentSyncOutcome.failed(
                    JiraSyncStatus.ERROR,
                    "HTTP " + raw + " permisos o credenciales insuficientes en " + context + "."
            );
        }
        if (raw == 413) {
            return AttachmentSyncOutcome.failed(
                    JiraSyncStatus.ERROR,
                    "HTTP 413 archivo excede el límite configurado en Jira Service Management durante " + context + "."
            );
        }
        return AttachmentSyncOutcome.failed(
                JiraSyncStatus.ERROR,
                sanitizeErrorMessage("HTTP " + raw + " error al ejecutar " + context + ".")
        );
    }

    public String sanitizeErrorMessage(String raw) {
        if (raw == null || raw.isBlank()) {
            return "Error de integración con Jira Service Management.";
        }
        String sanitized = AUTH_HEADER_REDACTION_PATTERN.matcher(raw).replaceAll("$1 ***");
        if (jiraProperties.getApiToken() != null && !jiraProperties.getApiToken().isBlank()) {
            sanitized = sanitized.replace(jiraProperties.getApiToken().trim(), "***");
        }
        sanitized = sanitized.replaceAll("[\\r\\n]+", " ").trim();
        return sanitized.length() > 400 ? sanitized.substring(0, 400) + "..." : sanitized;
    }

    private boolean isConfigured() {
        return !isBlank(jiraProperties.getBaseUrl())
                && !isBlank(jiraProperties.getServiceDeskId())
                && !isBlank(jiraProperties.getAccountEmail())
                && !isBlank(jiraProperties.getApiToken());
    }

    private String normalizeBaseUrl(String raw) {
        String trimmed = raw != null ? raw.trim() : "";
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    private static boolean isBlank(String val) {
        return val == null || val.trim().isEmpty();
    }

    private static String firstNonBlank(String a, String b) {
        return !isBlank(a) ? a : (!isBlank(b) ? b : "");
    }

    public record ExistingJiraAttachment(String jiraAttachmentId, String filename, long size) {}

    public static final class AttachmentSyncOutcome {
        private final boolean synced;
        private final JiraSyncStatus targetStatus;
        private final String tempAttachmentId;
        private final String jiraAttachmentId;
        private final Long remoteSize;
        private final String sanitizedError;

        private AttachmentSyncOutcome(
                boolean synced,
                JiraSyncStatus targetStatus,
                String tempAttachmentId,
                String jiraAttachmentId,
                Long remoteSize,
                String sanitizedError) {
            this.synced = synced;
            this.targetStatus = targetStatus;
            this.tempAttachmentId = tempAttachmentId;
            this.jiraAttachmentId = jiraAttachmentId;
            this.remoteSize = remoteSize;
            this.sanitizedError = sanitizedError;
        }

        public static AttachmentSyncOutcome synced(String tempId, String jiraAttachmentId, Long remoteSize) {
            return new AttachmentSyncOutcome(true, JiraSyncStatus.SYNCED, tempId, jiraAttachmentId, remoteSize, null);
        }

        public static AttachmentSyncOutcome failed(JiraSyncStatus status, String sanitizedError) {
            return new AttachmentSyncOutcome(false, status, null, null, null, sanitizedError);
        }

        public boolean isSynced() { return synced; }
        public JiraSyncStatus getTargetStatus() { return targetStatus; }
        public String getTempAttachmentId() { return tempAttachmentId; }
        public String getJiraAttachmentId() { return jiraAttachmentId; }
        public Long getRemoteSize() { return remoteSize; }
        public String getSanitizedError() { return sanitizedError; }
    }
}
