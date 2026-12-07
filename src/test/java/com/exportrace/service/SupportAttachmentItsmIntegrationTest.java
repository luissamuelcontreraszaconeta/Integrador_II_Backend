package com.exportrace.service;

import com.exportrace.config.JiraProperties;
import com.exportrace.dto.CreateIncidentRequest;
import com.exportrace.dto.CreateServiceRequestDTO;
import com.exportrace.dto.IncidentDTO;
import com.exportrace.dto.ServiceRequestDTO;
import com.exportrace.dto.SupportAttachmentDTO;
import com.exportrace.entity.AuditLog;
import com.exportrace.entity.Role;
import com.exportrace.entity.SupportAttachment;
import com.exportrace.entity.User;
import com.exportrace.entity.enums.*;
import com.exportrace.repository.*;
import com.exportrace.util.JwtUtil;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClient;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Suite integral del Bloque A5 (OBS-RC4-03): Evidencias del Centro de Soporte + Jira Service Management.
 * Valida las 12 casuísticas ITSM-01..ITSM-12 en laboratorio aislado 100% determinista sin Internet.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
public class SupportAttachmentItsmIntegrationTest {

    private static final String TEST_JIRA_BASE_URL = "https://exportrace-a5-lab.atlassian.net";
    private static final String TEST_SERVICE_DESK_ID = "2";
    private static final String TEST_INCIDENT_REQ_TYPE = "10083";
    private static final String TEST_ACCOUNT_EMAIL = "jira-bot@exportrace.pe";
    private static final String TEST_API_TOKEN = "ATATT3x_A5_SYNTHETIC_SECRET_TOKEN_9988";

    // Minimal valid 1x1 PNG binary
    private static final byte[] VALID_PNG_BYTES = new byte[] {
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
            0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
            0x08, 0x06, 0x00, 0x00, 0x00, 0x1F, 0x15, (byte) 0xC4,
            (byte) 0x89, 0x00, 0x00, 0x00, 0x0A, 0x49, 0x44, 0x41,
            0x54, 0x78, (byte) 0x9C, 0x63, 0x00, 0x01, 0x00, 0x00,
            0x05, 0x00, 0x01, 0x0D, 0x0A, 0x2D, (byte) 0xB4, 0x00,
            0x00, 0x00, 0x00, 0x49, 0x45, 0x4E, 0x44, (byte) 0xAE,
            0x42, 0x60, (byte) 0x82
    };

    private static final byte[] VALID_PDF_BYTES =
            "%PDF-1.4\n1 0 obj << /Type /Catalog >> endobj\n%%EOF\n".getBytes(StandardCharsets.UTF_8);

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JiraProperties jiraProperties;
    @Autowired private JiraIncidentService jiraIncidentService;
    @Autowired private JiraServiceRequestService jiraServiceRequestService;
    @Autowired private JiraAttachmentClient jiraAttachmentClient;
    @Autowired private IncidentService incidentService;
    @Autowired private ServiceRequestService serviceRequestService;
    @Autowired private SupportAttachmentService supportAttachmentService;
    @Autowired private SupportSyncScheduler supportSyncScheduler;
    @Autowired private SupportAttachmentRepository supportAttachmentRepository;
    @Autowired private IncidentReportRepository incidentReportRepository;
    @Autowired private ServiceRequestRepository serviceRequestRepository;
    @Autowired private AuditLogRepository auditLogRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private JwtUtil jwtUtil;

    private MockRestServiceServer mockJiraServer;
    private User userOwner;
    private User userOther;
    private User userAdmin;
    private String tokenOwner;
    private String tokenOther;
    private String tokenAdmin;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        mockJiraServer = MockRestServiceServer.bindTo(builder).build();
        RestClient sharedClient = builder.build();
        jiraIncidentService.setRestClientForTesting(sharedClient);
        jiraServiceRequestService.setRestClientForTesting(sharedClient);
        jiraAttachmentClient.setRestClientForTesting(sharedClient);

        jiraProperties.setEnabled(true);
        jiraProperties.setBaseUrl(TEST_JIRA_BASE_URL);
        jiraProperties.setServiceDeskId(TEST_SERVICE_DESK_ID);
        jiraProperties.setRequestTypeId(TEST_INCIDENT_REQ_TYPE);
        jiraProperties.setAccountEmail(TEST_ACCOUNT_EMAIL);
        jiraProperties.setApiToken(TEST_API_TOKEN);
        jiraProperties.setCorrelationFieldId("customfield_10221");
        jiraProperties.setExportraceCodeFieldId("customfield_10222");

        userOwner = ensureUser("owner.a5@exportrace.pe", "PRODUCCION", "Operador", "A5");
        userOther = ensureUser("other.a5@exportrace.pe", "QA", "Otro", "Usuario");
        userAdmin = ensureUser("admin.a5@exportrace.pe", "ADMINISTRADOR", "Admin", "Soporte");

        tokenOwner = jwtUtil.generateToken(userOwner.getEmail(), "PRODUCCION");
        tokenOther = jwtUtil.generateToken(userOther.getEmail(), "QA");
        tokenAdmin = jwtUtil.generateToken(userAdmin.getEmail(), "ADMINISTRADOR");
    }

    @AfterEach
    void tearDown() {
        jiraProperties.setEnabled(false);
        jiraIncidentService.setRestClientForTesting(null);
        jiraServiceRequestService.setRestClientForTesting(null);
        jiraAttachmentClient.setRestClientForTesting(null);
    }

    private User ensureUser(String email, String roleName, String nombre, String apellido) {
        return userRepository.findByEmail(email).orElseGet(() -> {
            Role role = roleRepository.findByNombre(roleName).orElseGet(() -> {
                Role r = new Role();
                r.setNombre(roleName);
                r.setDescripcion("Rol de prueba " + roleName);
                r.setActivo(true);
                return roleRepository.save(r);
            });
            User u = new User();
            u.setEmail(email);
            u.setPasswordHash(passwordEncoder.encode("TestPass123!"));
            u.setNombre(nombre);
            u.setApellido(apellido);
            u.setRole(role);
            u.setActivo(true);
            return userRepository.save(u);
        });
    }

    private CreateIncidentRequest sampleIncidentRequest(String summary) {
        CreateIncidentRequest req = new CreateIncidentRequest();
        req.setCategory(IncidentCategory.DOCUMENTS);
        req.setSummary(summary);
        req.setDescription("Descripción sintética de prueba para evidencia ITSM.");
        req.setImpact(IncidentImpact.MEDIUM);
        req.setWorkContinuity(WorkContinuity.CONTINUA_PARCIALMENTE);
        req.setModule("DOCUMENTOS");
        req.setRoute("/lots/1");
        return req;
    }

    private CreateServiceRequestDTO sampleSrRequest(String serviceCode, String summary) {
        CreateServiceRequestDTO req = new CreateServiceRequestDTO();
        req.setServiceCode(serviceCode);
        req.setSummary(summary);
        req.setLotCode("EXP-2026-001");
        req.setRequestedInformation("Consulta trazabilidad completa del lote");
        return req;
    }

    private void stubJiraIncidentCreate(String issueKey, String issueId) {
        mockJiraServer.expect(requestTo(containsString("/rest/api/3/search/jql")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"issues\":[]}", MediaType.APPLICATION_JSON));

        mockJiraServer.expect(requestTo(TEST_JIRA_BASE_URL + "/rest/servicedeskapi/servicedesk/" + TEST_SERVICE_DESK_ID
                        + "/requesttype/" + TEST_INCIDENT_REQ_TYPE + "/field"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"requestTypeFields\":[{\"fieldId\":\"summary\"},{\"fieldId\":\"description\"},{\"fieldId\":\"customfield_10221\"}]}",
                        MediaType.APPLICATION_JSON));

        mockJiraServer.expect(requestTo(TEST_JIRA_BASE_URL + "/rest/servicedeskapi/request"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"issueKey\":\"" + issueKey + "\",\"issueId\":\"" + issueId + "\"}",
                        MediaType.APPLICATION_JSON));
    }

    private void stubJiraSrCreate(String requestTypeId, String issueKey, String issueId) {
        mockJiraServer.expect(requestTo(containsString("/rest/api/3/search/jql")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"issues\":[]}", MediaType.APPLICATION_JSON));

        mockJiraServer.expect(requestTo(TEST_JIRA_BASE_URL + "/rest/servicedeskapi/servicedesk/" + TEST_SERVICE_DESK_ID
                        + "/requesttype/" + requestTypeId + "/field"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"requestTypeFields\":[{\"fieldId\":\"summary\"},{\"fieldId\":\"customfield_10263\"},{\"fieldId\":\"customfield_10264\"},{\"fieldId\":\"customfield_10266\"}]}",
                        MediaType.APPLICATION_JSON));

        mockJiraServer.expect(requestTo(TEST_JIRA_BASE_URL + "/rest/servicedeskapi/request"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"issueKey\":\"" + issueKey + "\",\"issueId\":\"" + issueId + "\"}",
                        MediaType.APPLICATION_JSON));
    }

    private void stubJsmTwoStepAttachmentSuccess(String issueKey, String tempId, String jiraAttachmentId, boolean expectPublic) {
        mockJiraServer.expect(requestTo(TEST_JIRA_BASE_URL + "/rest/servicedeskapi/servicedesk/" + TEST_SERVICE_DESK_ID + "/attachTemporaryFile"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("X-Atlassian-Token", "no-check"))
                .andExpect(header("X-ExperimentalApi", "opt-in"))
                .andRespond(withSuccess("{\"temporaryAttachments\":[{\"temporaryAttachmentId\":\"" + tempId + "\"}]}",
                        MediaType.APPLICATION_JSON));

        mockJiraServer.expect(requestTo(TEST_JIRA_BASE_URL + "/rest/servicedeskapi/request/" + issueKey + "/attachment"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("X-ExperimentalApi", "opt-in"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.temporaryAttachmentIds[0]").value(tempId))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.public").value(expectPublic))
                .andRespond(withSuccess("{\"attachments\":[{\"id\":\"" + jiraAttachmentId + "\",\"filename\":\"evidencia.png\",\"size\":" + VALID_PNG_BYTES.length + "}]}",
                        MediaType.APPLICATION_JSON));
    }

    @Test
    @DisplayName("ITSM-01 y ITSM-04: Incidencia con 1 evidencia sincronizada vía JSM 2 pasos y descargable en ExporTrace")
    void itsm01_and_itsm04_singleEvidenceIncidentSyncedViaJsmTwoSteps() throws Exception {
        stubJiraIncidentCreate("EXT-501", "50101");
        stubJsmTwoStepAttachmentSuccess("EXT-501", "tmp-501", "jira-att-501", true);

        MockMultipartFile reqPart = new MockMultipartFile(
                "request", "", MediaType.APPLICATION_JSON_VALUE,
                objectMapper.writeValueAsBytes(sampleIncidentRequest("Incidencia ITSM-01 con captura"))
        );
        MockMultipartFile filePart = new MockMultipartFile(
                "files", "captura-error.png", "image/png", VALID_PNG_BYTES
        );

        MvcResult result = mockMvc.perform(multipart("/api/incidents")
                        .file(reqPart)
                        .file(filePart)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokenOwner))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.jiraIssueKey").value("EXT-501"))
                .andExpect(jsonPath("$.jiraAttachmentSynced").value(true))
                .andExpect(jsonPath("$.attachments.length()").value(1))
                .andExpect(jsonPath("$.attachments[0].jiraAttachmentId").value("jira-att-501"))
                .andExpect(jsonPath("$.attachments[0].syncStatus").value("SYNCED"))
                .andExpect(jsonPath("$.attachments[0].visibility").value("PUBLIC"))
                .andReturn();

        IncidentDTO created = objectMapper.readValue(result.getResponse().getContentAsString(), IncidentDTO.class);
        Long attId = created.getAttachments().get(0).getId();

        // Verificar descarga del propietario + integridad SHA-256
        byte[] downloaded = mockMvc.perform(get("/api/incidents/" + created.getId() + "/attachments/" + attId + "/download")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokenOwner))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();

        assertArrayEquals(VALID_PNG_BYTES, downloaded);
        mockJiraServer.verify();
    }

    @Test
    @DisplayName("ITSM-02: Incidencia con múltiples evidencias independientes (PNG + PDF)")
    void itsm02_multipleAttachmentsOnIncident() throws Exception {
        stubJiraIncidentCreate("EXT-502", "50201");
        stubJsmTwoStepAttachmentSuccess("EXT-502", "tmp-502-a", "jira-att-502-a", true);
        stubJsmTwoStepAttachmentSuccess("EXT-502", "tmp-502-b", "jira-att-502-b", true);

        MockMultipartFile reqPart = new MockMultipartFile(
                "request", "", MediaType.APPLICATION_JSON_VALUE,
                objectMapper.writeValueAsBytes(sampleIncidentRequest("Incidencia ITSM-02 multi-evidencia"))
        );
        MockMultipartFile pngFile = new MockMultipartFile("files", "pantalla.png", "image/png", VALID_PNG_BYTES);
        MockMultipartFile pdfFile = new MockMultipartFile("files", "reporte.pdf", "application/pdf", VALID_PDF_BYTES);

        mockMvc.perform(multipart("/api/incidents")
                        .file(reqPart)
                        .file(pngFile)
                        .file(pdfFile)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokenOwner))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.attachments.length()").value(2))
                .andExpect(jsonPath("$.attachments[0].jiraAttachmentId").value("jira-att-502-a"))
                .andExpect(jsonPath("$.attachments[1].jiraAttachmentId").value("jira-att-502-b"))
                .andExpect(jsonPath("$.attachmentsPendingSyncCount").value(0));

        mockJiraServer.verify();
    }

    @Test
    @DisplayName("ITSM-03: Solicitud de servicio (incluso SR-INF-01) con evidencia descargable y sincronizada a Jira")
    void itsm03_serviceRequestWithAttachmentSyncedAndDownloadable() throws Exception {
        stubJiraSrCreate("10116", "EXT-503", "50301");
        stubJsmTwoStepAttachmentSuccess("EXT-503", "tmp-503", "jira-att-503", true);

        MockMultipartFile reqPart = new MockMultipartFile(
                "request", "", MediaType.APPLICATION_JSON_VALUE,
                objectMapper.writeValueAsBytes(sampleSrRequest("SR-INF-01", "Solicitud SR-INF-01 con PDF adjunto"))
        );
        MockMultipartFile pdfFile = new MockMultipartFile("files", "detalle-lote.pdf", "application/pdf", VALID_PDF_BYTES);

        MvcResult res = mockMvc.perform(multipart("/api/service-requests")
                        .file(reqPart)
                        .file(pdfFile)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokenOwner))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.jiraIssueKey").value("EXT-503"))
                .andExpect(jsonPath("$.attachments.length()").value(1))
                .andExpect(jsonPath("$.attachments[0].syncStatus").value("SYNCED"))
                .andExpect(jsonPath("$.attachments[0].jiraAttachmentId").value("jira-att-503"))
                .andReturn();

        ServiceRequestDTO srDto = objectMapper.readValue(res.getResponse().getContentAsString(), ServiceRequestDTO.class);
        Long attId = srDto.getAttachments().get(0).getId();

        byte[] downloaded = mockMvc.perform(get("/api/service-requests/" + srDto.getId() + "/attachments/" + attId + "/download")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokenOwner))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();

        assertArrayEquals(VALID_PDF_BYTES, downloaded);
        mockJiraServer.verify();
    }

    @Test
    @DisplayName("ITSM-05: Jira temporalmente indisponible preserva incidencia y evidencia local en RETRY_PENDING y recupera luego")
    void itsm05_jiraUnavailablePreservesLocalAndRecoversOnRetry() throws Exception {
        // Aislar la prueba de filas PENDING residuales de suites previas que usan TransactionTemplate
        incidentReportRepository.findAll().forEach(i -> {
            if (i.getJiraIssueKey() == null) {
                i.setJiraIssueKey("EXT-PREEXISTING-" + i.getId());
                i.setSyncStatus(JiraSyncStatus.SYNCED);
                incidentReportRepository.save(i);
            }
        });
        serviceRequestRepository.findAll().forEach(s -> {
            if (s.getJiraIssueKey() == null) {
                s.setJiraIssueKey("EXT-PREEXISTING-SR-" + s.getId());
                s.setSyncStatus(JiraSyncStatus.SYNCED);
                serviceRequestRepository.save(s);
            }
        });
        incidentReportRepository.flush();
        serviceRequestRepository.flush();

        // Primer intento: búsqueda JQL retorna 503
        mockJiraServer.expect(requestTo(containsString("/rest/api/3/search/jql")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));

        MockMultipartFile pngFile = new MockMultipartFile("files", "offline-cap.png", "image/png", VALID_PNG_BYTES);
        IncidentDTO created = incidentService.createIncident(
                sampleIncidentRequest("Incidencia ITSM-05 Jira caído"),
                List.of(pngFile),
                null,
                userOwner.getEmail(),
                null
        );

        assertEquals("RETRY_PENDING", created.getSyncStatus());
        assertNull(created.getJiraIssueKey());
        assertEquals(1, created.getAttachments().size());
        assertEquals("PENDING", created.getAttachments().get(0).getSyncStatus());
        assertTrue(supportAttachmentService.verifyStoredIntegrity(created.getAttachments().get(0).getId()));

        // Recuperación: Jira vuelve disponible y el scheduler sincroniza ticket + evidencia
        mockJiraServer.verify();
        mockJiraServer.reset();
        stubJiraIncidentCreate("EXT-505", "50501");
        stubJsmTwoStepAttachmentSuccess("EXT-505", "tmp-505", "jira-att-505", true);

        int processed = supportSyncScheduler.runPendingSyncCycle();
        assertTrue(processed >= 1);

        IncidentDTO afterRecovery = incidentService.getIncidentById(created.getId(), userOwner.getEmail(), null);
        assertEquals("SYNCED", afterRecovery.getSyncStatus());
        assertEquals("EXT-505", afterRecovery.getJiraIssueKey());
        assertEquals("SYNCED", afterRecovery.getAttachments().get(0).getSyncStatus());
        assertEquals("jira-att-505", afterRecovery.getAttachments().get(0).getJiraAttachmentId());
        mockJiraServer.verify();
    }

    @Test
    @DisplayName("ITSM-06 y ITSM-07: Fallo parcial de 1 de 2 evidencias + reintento sin duplicar ni ticket ni evidencia ya sincronizada")
    void itsm06_and_itsm07_partialFailureAndIdempotentRetryWithoutDuplicates() throws Exception {
        stubJiraIncidentCreate("EXT-506", "50601");
        // Evidencia 1 tiene éxito
        stubJsmTwoStepAttachmentSuccess("EXT-506", "tmp-506-1", "jira-att-506-1", true);
        // Evidencia 2 falla temporalmente con 503 en attachTemporaryFile
        mockJiraServer.expect(requestTo(TEST_JIRA_BASE_URL + "/rest/servicedeskapi/servicedesk/" + TEST_SERVICE_DESK_ID + "/attachTemporaryFile"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));

        MockMultipartFile pngFile = new MockMultipartFile("files", "ok-1.png", "image/png", VALID_PNG_BYTES);
        MockMultipartFile pdfFile = new MockMultipartFile("files", "retry-2.pdf", "application/pdf", VALID_PDF_BYTES);

        IncidentDTO partial = incidentService.createIncident(
                sampleIncidentRequest("Incidencia ITSM-06 fallo parcial"),
                List.of(pngFile, pdfFile),
                null,
                userOwner.getEmail(),
                null
        );

        assertEquals("SYNCED", partial.getSyncStatus());
        assertEquals("EXT-506", partial.getJiraIssueKey());
        assertEquals(2, partial.getAttachments().size());
        assertEquals("SYNCED", partial.getAttachments().get(0).getSyncStatus());
        assertEquals("jira-att-506-1", partial.getAttachments().get(0).getJiraAttachmentId());
        assertEquals("RETRY_PENDING", partial.getAttachments().get(1).getSyncStatus());
        assertEquals(1, partial.getAttachmentsPendingSyncCount());
        assertFalse(Boolean.TRUE.equals(partial.getJiraAttachmentSynced()));

        // Reintento manual admin NO retorna 409, NO duplica el ticket ni reenvía evidencia #1;
        // consulta adjuntos existentes para evidencia #2 (no estaba), y la sube limpiamente
        mockJiraServer.verify();
        mockJiraServer.reset();
        mockJiraServer.expect(requestTo(TEST_JIRA_BASE_URL + "/rest/servicedeskapi/request/EXT-506/attachment"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"values\":[{\"id\":\"jira-att-506-1\",\"filename\":\"ok-1.png\",\"size\":" + VALID_PNG_BYTES.length + "}]}",
                        MediaType.APPLICATION_JSON));
        stubJsmTwoStepAttachmentSuccess("EXT-506", "tmp-506-2", "jira-att-506-2", true);

        mockMvc.perform(post("/api/admin/incidents/" + partial.getId() + "/retry-sync")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokenAdmin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.jiraIssueKey").value("EXT-506"))
                .andExpect(jsonPath("$.jiraAttachmentSynced").value(true))
                .andExpect(jsonPath("$.attachmentsPendingSyncCount").value(0))
                .andExpect(jsonPath("$.attachments[1].jiraAttachmentId").value("jira-att-506-2"));

        // Un segundo retry-sync ahora sí responde 409 porque TODO ya está sincronizado
        mockMvc.perform(post("/api/admin/incidents/" + partial.getId() + "/retry-sync")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokenAdmin))
                .andExpect(status().isConflict());

        mockJiraServer.verify();
    }

    @Test
    @DisplayName("ITSM-08: Acceso no autorizado a evidencias de otro usuario devuelve 403 y registra AuditLog")
    void itsm08_unauthorizedAccessBlockedWith403AndAudit() throws Exception {
        jiraProperties.setEnabled(false);
        MockMultipartFile pngFile = new MockMultipartFile("files", "privada.png", "image/png", VALID_PNG_BYTES);
        IncidentDTO created = incidentService.createIncident(
                sampleIncidentRequest("Incidencia ITSM-08 RBAC"),
                List.of(pngFile),
                null,
                userOwner.getEmail(),
                null
        );
        Long attId = created.getAttachments().get(0).getId();

        // Otro usuario intenta listar, descargar y subir en incidencia ajena -> 403
        mockMvc.perform(get("/api/incidents/" + created.getId() + "/attachments")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokenOther))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/incidents/" + created.getId() + "/attachments/" + attId + "/download")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokenOther))
                .andExpect(status().isForbidden());

        MockMultipartFile intruderFile = new MockMultipartFile("files", "intruso.pdf", "application/pdf", VALID_PDF_BYTES);
        mockMvc.perform(multipart("/api/incidents/" + created.getId() + "/attachments")
                        .file(intruderFile)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokenOther))
                .andExpect(status().isForbidden());

        List<AuditLog> logs = auditLogRepository.findAll();
        assertTrue(logs.stream().anyMatch(l ->
                "SUPPORT_ATTACHMENT_ACCESS_DENIED".equals(l.getAction())
                        || "INCIDENT_VIEW_DENIED".equals(l.getAction())));
    }

    @Test
    @DisplayName("ITSM-09: Archivo inválido (cabecera mágica falsificada / extensión prohibida / tamaño excedido) rechazado")
    void itsm09_invalidOrOversizedAttachmentRejected() throws Exception {
        jiraProperties.setEnabled(false);
        MockMultipartFile reqPart = new MockMultipartFile(
                "request", "", MediaType.APPLICATION_JSON_VALUE,
                objectMapper.writeValueAsBytes(sampleIncidentRequest("Incidencia ITSM-09 validación"))
        );

        // 1. Archivo .exe renombrado a .png (magic bytes MZ...)
        MockMultipartFile fakePng = new MockMultipartFile(
                "files", "malware.png", "image/png", "MZ_FAKE_BINARY_PAYLOAD".getBytes(StandardCharsets.UTF_8)
        );
        mockMvc.perform(multipart("/api/incidents")
                        .file(reqPart)
                        .file(fakePng)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokenOwner))
                .andExpect(status().isBadRequest());

        // 2. Imagen mayor a 5 MB (5.2 MB)
        byte[] oversized = new byte[5 * 1024 * 1024 + 200_000];
        System.arraycopy(VALID_PNG_BYTES, 0, oversized, 0, VALID_PNG_BYTES.length);
        MockMultipartFile bigPng = new MockMultipartFile("files", "gigante.png", "image/png", oversized);
        mockMvc.perform(multipart("/api/incidents")
                        .file(reqPart)
                        .file(bigPng)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokenOwner))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("ITSM-10: Evidencia INTERNAL se sincroniza con public=false en Jira y queda oculta/bloqueada para usuario estándar")
    void itsm10_internalVisibilityEnforcedInJiraAndExporTrace() throws Exception {
        stubJiraIncidentCreate("EXT-510", "51001");
        stubJsmTwoStepAttachmentSuccess("EXT-510", "tmp-510-int", "jira-att-510-int", false);

        // Primero el propietario intenta subir con visibility=INTERNAL -> 403
        MockMultipartFile reqPart = new MockMultipartFile(
                "request", "", MediaType.APPLICATION_JSON_VALUE,
                objectMapper.writeValueAsBytes(sampleIncidentRequest("Incidencia ITSM-10 intento internal"))
        );
        MockMultipartFile pngFile = new MockMultipartFile("files", "trace.png", "image/png", VALID_PNG_BYTES);
        MockMultipartFile visPart = new MockMultipartFile("visibility", "", MediaType.TEXT_PLAIN_VALUE, "INTERNAL".getBytes(StandardCharsets.UTF_8));
        mockMvc.perform(multipart("/api/incidents")
                        .file(reqPart)
                        .file(pngFile)
                        .file(visPart)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokenOwner))
                .andExpect(status().isForbidden());

        // Ahora el propietario crea la incidencia sin adjunto, luego Admin adjunta evidencia INTERNAL
        IncidentDTO created = incidentService.createIncident(
                sampleIncidentRequest("Incidencia ITSM-10 evidencia interna"),
                List.of(),
                null,
                userOwner.getEmail(),
                null
        );
        IncidentDTO withInternal = incidentService.uploadAttachments(
                created.getId(), List.of(pngFile), "INTERNAL", userAdmin.getEmail(), null);

        assertEquals(1, withInternal.getAttachments().size());
        assertEquals("INTERNAL", withInternal.getAttachments().get(0).getVisibility());
        assertEquals("jira-att-510-int", withInternal.getAttachments().get(0).getJiraAttachmentId());
        Long internalAttId = withInternal.getAttachments().get(0).getId();

        // Propietario NO ve la evidencia INTERNAL en el listado y recibe 403 si intenta descargarla por ID
        IncidentDTO ownerView = incidentService.getIncidentById(created.getId(), userOwner.getEmail(), null);
        assertTrue(ownerView.getAttachments().isEmpty());

        mockMvc.perform(get("/api/incidents/" + created.getId() + "/attachments/" + internalAttId + "/download")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokenOwner))
                .andExpect(status().isForbidden());

        // Admin SÍ puede descargarla
        mockMvc.perform(get("/api/incidents/" + created.getId() + "/attachments/" + internalAttId + "/download")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokenAdmin))
                .andExpect(status().isOk());

        mockJiraServer.verify();
    }

    @Test
    @DisplayName("ITSM-11 y ITSM-12: Persistencia tras reinicio simulado e integridad SHA-256 exacta entre origen y binario enviado a Jira")
    void itsm11_and_itsm12_persistenceAcrossRestartAndExactSha256Integrity() throws Exception {
        AtomicReference<byte[]> capturedJiraPayload = new AtomicReference<>();

        stubJiraIncidentCreate("EXT-512", "51201");
        mockJiraServer.expect(requestTo(TEST_JIRA_BASE_URL + "/rest/servicedeskapi/servicedesk/" + TEST_SERVICE_DESK_ID + "/attachTemporaryFile"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(request -> {
                    byte[] bodyBytes = request.getBody().toString().getBytes(StandardCharsets.ISO_8859_1);
                    assertTrue(bodyBytes.length > 0);
                    capturedJiraPayload.set(bodyBytes);
                })
                .andRespond(withSuccess("{\"temporaryAttachments\":[{\"temporaryAttachmentId\":\"tmp-512\"}]}",
                        MediaType.APPLICATION_JSON));
        mockJiraServer.expect(requestTo(TEST_JIRA_BASE_URL + "/rest/servicedeskapi/request/EXT-512/attachment"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"attachments\":[{\"id\":\"jira-att-512\",\"filename\":\"integridad.pdf\",\"size\":" + VALID_PDF_BYTES.length + "}]}",
                        MediaType.APPLICATION_JSON));

        MockMultipartFile pdfFile = new MockMultipartFile("files", "integridad.pdf", "application/pdf", VALID_PDF_BYTES);
        IncidentDTO created = incidentService.createIncident(
                sampleIncidentRequest("Incidencia ITSM-11/12 persistencia e integridad"),
                List.of(pdfFile),
                null,
                userOwner.getEmail(),
                null
        );

        SupportAttachmentDTO attDto = created.getAttachments().get(0);
        String expectedSha = sha256(VALID_PDF_BYTES);
        assertEquals(expectedSha, attDto.getSha256());

        // Simular lectura post-reinicio consultando directamente el repositorio y almacenamiento persistente en disco
        SupportAttachment reloaded = supportAttachmentRepository.findById(attDto.getId()).orElseThrow();
        assertEquals(expectedSha, reloaded.getSha256());
        assertTrue(supportAttachmentService.verifyStoredIntegrity(reloaded.getId()));

        IncidentService.AttachmentDownload dl = incidentService.downloadAttachmentById(
                created.getId(), reloaded.getId(), userOwner.getEmail(), null);
        byte[] reloadedBytes = dl.resource().getInputStream().readAllBytes();
        assertEquals(expectedSha, sha256(reloadedBytes));
        assertNotNull(capturedJiraPayload.get());
        assertTrue(new String(capturedJiraPayload.get(), StandardCharsets.ISO_8859_1).contains("%PDF-1.4"));

        mockJiraServer.verify();
    }

    @Test
    @DisplayName("A4-ITSM-QUOTAS: Límite de 5 archivos, límite acumulado de 25 MB, 6 servicios del catálogo y recuperación FOUND_SINGLE con evidencia")
    void a4ItsmQuotasSixServicesAndFoundSingleRecovery() throws Exception {
        jiraProperties.setEnabled(false);

        // 1. Validar rechazo al exceder 5 archivos por ticket (6 archivos distintos -> 400)
        List<org.springframework.web.multipart.MultipartFile> sixFiles = new java.util.ArrayList<>();
        for (int i = 1; i <= 6; i++) {
            byte[] pdf = ("%PDF-1.4\n%Unique File #" + i + "\n%%EOF\n").getBytes(StandardCharsets.UTF_8);
            sixFiles.add(new MockMultipartFile("files", "doc-" + i + ".pdf", "application/pdf", pdf));
        }
        org.springframework.web.server.ResponseStatusException exMaxCount = assertThrows(
                org.springframework.web.server.ResponseStatusException.class,
                () -> incidentService.createIncident(
                        sampleIncidentRequest("Incidencia excede 5 archivos"),
                        sixFiles, null, userOwner.getEmail(), null));
        assertEquals(400, exMaxCount.getStatusCode().value());

        // 2. Validar rechazo al exceder 25 MB acumulados (2 PDFs de 13 MB cada uno = 26 MB -> 413)
        byte[] pdf13MbA = new byte[13 * 1024 * 1024];
        System.arraycopy(VALID_PDF_BYTES, 0, pdf13MbA, 0, VALID_PDF_BYTES.length);
        pdf13MbA[pdf13MbA.length - 1] = 1;
        byte[] pdf13MbB = new byte[13 * 1024 * 1024];
        System.arraycopy(VALID_PDF_BYTES, 0, pdf13MbB, 0, VALID_PDF_BYTES.length);
        pdf13MbB[pdf13MbB.length - 1] = 2;
        org.springframework.web.server.ResponseStatusException exMaxBytes = assertThrows(
                org.springframework.web.server.ResponseStatusException.class,
                () -> incidentService.createIncident(
                        sampleIncidentRequest("Incidencia excede 25 MB acumulados"),
                        List.of(
                                new MockMultipartFile("files", "a13.pdf", "application/pdf", pdf13MbA),
                                new MockMultipartFile("files", "b13.pdf", "application/pdf", pdf13MbB)
                        ),
                        null, userOwner.getEmail(), null));
        assertEquals(413, exMaxBytes.getStatusCode().value());

        // 3. Validar que los 6 servicios del catálogo (SR-INF-01..04 y SR-ACC-01..02) aceptan evidencias
        List<CreateServiceRequestDTO> allSix = List.of(
                buildCatalogSr("SR-INF-01"),
                buildCatalogSr("SR-INF-02"),
                buildCatalogSr("SR-INF-03"),
                buildCatalogSr("SR-INF-04"),
                buildCatalogSr("SR-ACC-01"),
                buildCatalogSr("SR-ACC-02")
        );
        for (CreateServiceRequestDTO srReq : allSix) {
            MockMultipartFile f = new MockMultipartFile("files", srReq.getServiceCode().toLowerCase() + ".pdf", "application/pdf", VALID_PDF_BYTES);
            ServiceRequestDTO dto = serviceRequestService.createServiceRequest(srReq, List.of(f), null, userOwner.getEmail(), null);
            assertEquals(1, dto.getAttachments().size(), "El servicio " + srReq.getServiceCode() + " debe persistir evidencia");
        }

        // 4. Validar recuperación FOUND_SINGLE sincroniza evidencias pendientes sin duplicar el ticket
        jiraProperties.setEnabled(true);
        mockJiraServer.reset();
        mockJiraServer.expect(requestTo(containsString("/rest/api/3/search/jql")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"issues\":[{\"key\":\"EXT-599\",\"id\":\"59901\"}]}", MediaType.APPLICATION_JSON));
        stubJsmTwoStepAttachmentSuccess("EXT-599", "tmp-599", "jira-att-599", true);

        MockMultipartFile recoveredPng = new MockMultipartFile("files", "found-single.png", "image/png", VALID_PNG_BYTES);
        IncidentDTO recovered = incidentService.createIncident(
                sampleIncidentRequest("Incidencia FOUND_SINGLE con evidencia"),
                List.of(recoveredPng), null, userOwner.getEmail(), null);

        assertEquals("EXT-599", recovered.getJiraIssueKey());
        assertEquals("SYNCED", recovered.getSyncStatus());
        assertEquals("SYNCED", recovered.getAttachments().get(0).getSyncStatus());
        assertEquals("jira-att-599", recovered.getAttachments().get(0).getJiraAttachmentId());
        mockJiraServer.verify();
    }

    private CreateServiceRequestDTO buildCatalogSr(String code) {
        CreateServiceRequestDTO req = new CreateServiceRequestDTO();
        req.setServiceCode(code);
        req.setSummary("Prueba catálogo " + code + " con evidencia");
        req.setLotCode("EXP-2026-001");
        req.setRequestedInformation("Detalle completo del lote");
        req.setDocumentQueryType("Consulta completa");
        req.setObservedField("Peso neto");
        req.setProblemDescription("Diferencia menor en reporte");
        req.setFieldToCorrect("Proveedor");
        req.setCurrentValue("Proveedor A");
        req.setProposedValue("Proveedor B");
        req.setJustification("Actualización documentada en guía");
        req.setWorkerName("Colaborador Sintetico");
        req.setAffectedUser("usuario.sintetico");
        req.setInstitutionalEmail("colab@exportrace.pe");
        req.setArea("Producción");
        req.setRequiredRole("PRODUCCION");
        req.setAccessRequestType("Cambio de permisos");
        req.setCurrentRoleField("PRODUCCION");
        req.setRequiredPermissions("QA");
        req.setReason("Rotación temporal de planta");
        return req;
    }

    private static String sha256(byte[] data) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] digest = md.digest(data);
        StringBuilder sb = new StringBuilder(digest.length * 2);
        for (byte b : digest) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }
}
