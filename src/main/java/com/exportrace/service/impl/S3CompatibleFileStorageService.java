package com.exportrace.service.impl;

import com.exportrace.service.FileStorageService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.*;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * S3-compatible persistent object storage adapter (Cloudflare R2 / AWS S3).
 * Activated exclusively when storage.provider=s3 (STORAGE_PROVIDER=s3 in Render).
 * Bucket remains strictly private; all downloads are proxied through authenticated backend endpoints.
 */
@Service
@ConditionalOnProperty(name = "storage.provider", havingValue = "s3")
public class S3CompatibleFileStorageService implements FileStorageService {

    private static final Logger log = LoggerFactory.getLogger(S3CompatibleFileStorageService.class);

    private static final List<String> ALLOWED_MIME_TYPES = Arrays.asList("image/jpeg", "image/png", "image/webp", "image/jpg");
    private static final List<String> ALLOWED_EXTENSIONS = Arrays.asList(".jpg", ".jpeg", ".png", ".webp");
    private static final long MAX_IMAGE_SIZE = 5 * 1024 * 1024; // 5MB
    private static final long MAX_DOCUMENT_SIZE = 15 * 1024 * 1024; // 15MB

    private final S3Client s3Client;
    private final String bucketName;
    private final String keyPrefix;

    @Autowired
    public S3CompatibleFileStorageService(
            @Value("${storage.s3.endpoint:}") String endpoint,
            @Value("${storage.s3.bucket}") String bucketName,
            @Value("${storage.s3.region:auto}") String region,
            @Value("${storage.s3.access-key-id}") String accessKeyId,
            @Value("${storage.s3.secret-access-key}") String secretAccessKey,
            @Value("${storage.s3.key-prefix:exportrace}") String keyPrefix,
            @Value("${storage.s3.path-style-access:true}") boolean pathStyleAccess) {
        if (bucketName == null || bucketName.isBlank()) {
            throw new IllegalStateException("STORAGE_S3_BUCKET es obligatorio cuando STORAGE_PROVIDER=s3.");
        }
        if (accessKeyId == null || accessKeyId.isBlank() || secretAccessKey == null || secretAccessKey.isBlank()) {
            throw new IllegalStateException("STORAGE_S3_ACCESS_KEY_ID y STORAGE_S3_SECRET_ACCESS_KEY son obligatorios cuando STORAGE_PROVIDER=s3.");
        }
        if (containsControlCharsOrWhitespace(accessKeyId) || containsControlCharsOrWhitespace(secretAccessKey)) {
            throw new IllegalStateException("Las credenciales S3 contienen espacios o caracteres de control no válidos.");
        }

        String trimmedBucket = bucketName.trim();
        URI validatedEndpoint = (endpoint != null && !endpoint.isBlank())
                ? validateAndNormalizeEndpoint(endpoint, trimmedBucket)
                : null;

        S3ClientBuilder builder = S3Client.builder()
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(accessKeyId.trim(), secretAccessKey.trim())))
                .region(Region.of(region != null && !region.isBlank() ? region.trim() : "auto"))
                .serviceConfiguration(S3Configuration.builder()
                        .pathStyleAccessEnabled(pathStyleAccess)
                        .build());

        if (validatedEndpoint != null) {
            builder.endpointOverride(validatedEndpoint);
        }

        this.s3Client = builder.build();
        this.bucketName = trimmedBucket;
        this.keyPrefix = sanitizeSubPath(keyPrefix);
        log.info("[Storage-S3] Persistent S3-compatible storage initialized (bucket='{}', prefix='{}', endpointConfigured={})",
                this.bucketName, this.keyPrefix, validatedEndpoint != null);
    }

    static URI validateAndNormalizeEndpoint(String rawEndpoint, String bucketName) {
        if (rawEndpoint == null || rawEndpoint.isBlank()) {
            throw new IllegalStateException("STORAGE_S3_ENDPOINT no puede estar vacío.");
        }
        if (containsControlCharsOrWhitespace(rawEndpoint)) {
            throw new IllegalStateException("STORAGE_S3_ENDPOINT contiene espacios o caracteres de control inválidos.");
        }
        String trimmed = rawEndpoint.trim();
        URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("STORAGE_S3_ENDPOINT no es una URI válida (use formato https://<host>).");
        }
        String scheme = uri.getScheme();
        if (scheme == null || !(scheme.equalsIgnoreCase("https") || scheme.equalsIgnoreCase("http"))) {
            throw new IllegalStateException("STORAGE_S3_ENDPOINT debe utilizar esquema https:// (o http:// únicamente en laboratorio local).");
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new IllegalStateException("STORAGE_S3_ENDPOINT incompleto: falta el nombre de host válido.");
        }
        if (uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw new IllegalStateException("STORAGE_S3_ENDPOINT no debe incluir parámetros query (?) ni fragmentos (#).");
        }

        String rawPath = uri.getRawPath();
        String normalizedPath = rawPath != null ? rawPath.replaceAll("/+$", "") : "";
        String lowerHost = host.toLowerCase();

        // Cloudflare R2 requiere exclusivamente el endpoint de cuenta (https://<ACCOUNT_ID>.r2.cloudflarestorage.com) sin nombre de bucket en el path.
        if (lowerHost.endsWith(".r2.cloudflarestorage.com") && !normalizedPath.isEmpty()) {
            throw new IllegalStateException(
                    "STORAGE_S3_ENDPOINT incompatible con Cloudflare R2: utilice únicamente el endpoint base de cuenta sin incluir el nombre del bucket ni rutas adicionales en la URL.");
        }
        if (bucketName != null && !bucketName.isBlank()
                && (normalizedPath.equalsIgnoreCase("/" + bucketName.trim())
                || normalizedPath.toLowerCase().endsWith("/" + bucketName.trim().toLowerCase()))) {
            throw new IllegalStateException(
                    "STORAGE_S3_ENDPOINT no debe incluir el nombre del bucket en la ruta; el bucket se configura únicamente en STORAGE_S3_BUCKET.");
        }

        try {
            return new URI(scheme.toLowerCase(), null, host, uri.getPort(), normalizedPath.isEmpty() ? null : normalizedPath, null, null);
        } catch (Exception e) {
            throw new IllegalStateException("No se pudo normalizar STORAGE_S3_ENDPOINT.");
        }
    }

    private static boolean containsControlCharsOrWhitespace(String value) {
        if (value == null) return false;
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (Character.isWhitespace(ch) || Character.isISOControl(ch)) {
                return true;
            }
        }
        return false;
    }

    S3CompatibleFileStorageService(S3Client s3Client, String bucketName, String keyPrefix) {
        this.s3Client = s3Client;
        this.bucketName = bucketName;
        this.keyPrefix = sanitizeSubPath(keyPrefix);
    }

    @Override
    public StoredFile storeEvidence(MultipartFile file, String subDirectory) {
        if (file == null || file.isEmpty() || file.getSize() == 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "El archivo subido está vacío o es nulo.");
        }
        if (file.getSize() > MAX_IMAGE_SIZE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "El archivo excede el tamaño máximo permitido de 5MB.");
        }

        String cleanOriginalName = sanitizeFileName(file.getOriginalFilename(), "evidence.jpg");
        int extIndex = cleanOriginalName.lastIndexOf(".");
        if (extIndex <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "El archivo debe tener una extensión válida (.jpg, .jpeg, .png, .webp).");
        }
        String extension = cleanOriginalName.substring(extIndex).toLowerCase();
        if (!ALLOWED_EXTENSIONS.contains(extension)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Extensión de archivo no permitida: " + extension + ". Solo se admiten JPG, PNG y WEBP.");
        }

        String contentType = file.getContentType();
        if (contentType == null || !ALLOWED_MIME_TYPES.contains(contentType.toLowerCase())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Tipo MIME no permitido (" + contentType + "). Solo se aceptan imágenes JPEG, PNG o WEBP.");
        }

        byte[] content = readAllBytes(file);
        validateImageMagicBytes(content, extension);

        String storedFileName = UUID.randomUUID() + extension;
        String sanitizedSubDir = sanitizeSubPath(subDirectory);
        String relativePath = sanitizedSubDir.isEmpty() ? storedFileName : sanitizedSubDir + "/" + storedFileName;
        String sha256 = calculateSha256Bytes(content);

        putObject(relativePath, content, contentType, sha256);

        return new StoredFile(cleanOriginalName, storedFileName, relativePath, contentType, content.length, sha256);
    }

    @Override
    public StoredFile storeDocument(MultipartFile file, String subDirectory) {
        if (file == null || file.isEmpty() || file.getSize() == 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "El archivo de documento está vacío o es nulo.");
        }
        if (file.getSize() > MAX_DOCUMENT_SIZE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "El documento excede el tamaño máximo permitido de 15MB.");
        }

        String cleanOriginalName = sanitizeFileName(file.getOriginalFilename(), "document.pdf");
        if (!cleanOriginalName.toLowerCase().endsWith(".pdf")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "El archivo debe tener extensión .pdf.");
        }

        byte[] content = readAllBytes(file);
        if (!isPdfHeader(content)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "El archivo no es un documento PDF válido. Cabecera mágica corrupta o incompatible.");
        }

        String storedFileName = UUID.randomUUID() + ".pdf";
        String sanitizedSubDir = sanitizeSubPath(subDirectory != null ? subDirectory : "documents");
        String relativePath = sanitizedSubDir.isEmpty() ? storedFileName : sanitizedSubDir + "/" + storedFileName;
        String sha256 = calculateSha256Bytes(content);

        putObject(relativePath, content, "application/pdf", sha256);

        return new StoredFile(cleanOriginalName, storedFileName, relativePath, "application/pdf", content.length, sha256);
    }

    @Override
    public String storeFile(MultipartFile file, String subDirectory) {
        return storeEvidence(file, subDirectory).relativeStoragePath();
    }

    @Override
    public Resource loadFileAsResource(String relativePath) {
        if (relativePath == null || relativePath.trim().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Ruta de archivo no especificada.");
        }
        String sanitized = sanitizeSubPath(relativePath);
        String objectKey = buildObjectKey(sanitized);

        try {
            ResponseBytes<GetObjectResponse> objectBytes = s3Client.getObjectAsBytes(
                    GetObjectRequest.builder()
                            .bucket(bucketName)
                            .key(objectKey)
                            .build()
            );
            byte[] data = objectBytes.asByteArray();
            String fileName = Paths.get(sanitized).getFileName().toString();
            return new ByteArrayResource(data) {
                @Override
                public String getFilename() {
                    return fileName;
                }
            };
        } catch (NoSuchKeyException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "El archivo físico no existe en almacenamiento persistente: " + sanitized);
        } catch (S3Exception e) {
            if (e.statusCode() == 404) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "El archivo físico no existe en almacenamiento persistente: " + sanitized);
            }
            log.error("[Storage-S3] Error leyendo objeto '{}': {}", objectKey, e.getMessage(), e);
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "El almacenamiento persistente de archivos no está disponible temporalmente.");
        } catch (SdkClientException e) {
            log.error("[Storage-S3] Fallo de conectividad/timeout leyendo objeto '{}': {}", objectKey, e.getMessage(), e);
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "El almacenamiento persistente de archivos no está disponible temporalmente.");
        } catch (SdkException e) {
            log.error("[Storage-S3] Error SDK leyendo objeto '{}': {}", objectKey, e.getMessage(), e);
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "El almacenamiento persistente de archivos no está disponible temporalmente.");
        }
    }

    @Override
    public Resource loadFileAsResource(String fileName, String subDirectory) {
        String fullRelative = (subDirectory != null && !subDirectory.trim().isEmpty())
                ? subDirectory.trim() + "/" + fileName
                : fileName;
        return loadFileAsResource(fullRelative);
    }

    @Override
    public boolean verifyIntegrity(String relativePath, String expectedSha256) {
        if (expectedSha256 == null || expectedSha256.trim().isEmpty()) {
            return false;
        }
        try {
            Resource resource = loadFileAsResource(relativePath);
            try (InputStream is = resource.getInputStream()) {
                return expectedSha256.equalsIgnoreCase(calculateSha256(is));
            }
        } catch (Exception e) {
            log.warn("[Storage-S3] Integrity check failed for {}: {}", relativePath, e.getMessage());
            return false;
        }
    }

    @Override
    public String calculateSha256(InputStream inputStream) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[8192];
            int read;
            while ((read = inputStream.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
            return bytesToHex(digest.digest());
        } catch (Exception e) {
            throw new RuntimeException("Error calculando SHA-256", e);
        }
    }

    @Override
    public void deleteFile(String fileName, String subDirectory) {
        String path = (subDirectory != null && !subDirectory.trim().isEmpty())
                ? subDirectory.trim() + "/" + fileName
                : fileName;
        deleteFile(path);
    }

    @Override
    public void deleteFile(String relativePath) {
        if (relativePath == null || relativePath.trim().isEmpty()) return;
        String objectKey = buildObjectKey(sanitizeSubPath(relativePath));
        try {
            s3Client.deleteObject(DeleteObjectRequest.builder()
                    .bucket(bucketName)
                    .key(objectKey)
                    .build());
            log.info("[Storage-S3] Deleted object: {}", objectKey);
        } catch (Exception e) {
            log.warn("[Storage-S3] Could not delete object {}: {}", objectKey, e.getMessage());
        }
    }

    private void putObject(String relativePath, byte[] content, String contentType, String sha256) {
        String objectKey = buildObjectKey(relativePath);
        try {
            PutObjectRequest request = PutObjectRequest.builder()
                    .bucket(bucketName)
                    .key(objectKey)
                    .contentType(contentType)
                    .metadata(Map.of("sha256", sha256))
                    .build();
            s3Client.putObject(request, RequestBody.fromBytes(content));
            log.info("[Storage-S3] Stored object '{}' ({} bytes, sha256={})", objectKey, content.length, sha256);
        } catch (S3Exception | SdkClientException e) {
            log.error("[Storage-S3] Failed to upload object '{}': {}", objectKey, e.getMessage(), e);
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "No se pudo almacenar el archivo en el servicio de almacenamiento persistente.");
        } catch (SdkException e) {
            log.error("[Storage-S3] SDK error uploading object '{}': {}", objectKey, e.getMessage(), e);
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "No se pudo almacenar el archivo en el servicio de almacenamiento persistente.");
        }
    }

    private String buildObjectKey(String relativePath) {
        String clean = sanitizeSubPath(relativePath);
        return keyPrefix.isEmpty() ? clean : keyPrefix + "/" + clean;
    }

    private byte[] readAllBytes(MultipartFile file) {
        try {
            return file.getBytes();
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "No se pudo leer el contenido binario del archivo.", e);
        }
    }

    private String sanitizeFileName(String rawName, String fallback) {
        String name = rawName != null ? rawName : fallback;
        String clean = Paths.get(name).getFileName().toString();
        clean = StringUtils.cleanPath(clean).replaceAll("[^a-zA-Z0-9._-]", "_");
        return clean.isEmpty() ? fallback : clean;
    }

    private String sanitizeSubPath(String path) {
        if (path == null) return "";
        return path.replace('\\', '/')
                .replaceAll("\\.\\.+", "")
                .replaceAll("^/+", "")
                .replaceAll("/+$", "")
                .trim();
    }

    private void validateImageMagicBytes(byte[] header, String extension) {
        if (header == null || header.length < 4) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Archivo corrupto o ilegible.");
        }
        boolean isJpeg = header.length >= 3 && (header[0] & 0xFF) == 0xFF && (header[1] & 0xFF) == 0xD8 && (header[2] & 0xFF) == 0xFF;
        boolean isPng = header.length >= 8 && (header[0] & 0xFF) == 0x89 && (header[1] & 0xFF) == 0x50
                && (header[2] & 0xFF) == 0x4E && (header[3] & 0xFF) == 0x47
                && (header[4] & 0xFF) == 0x0D && (header[5] & 0xFF) == 0x0A
                && (header[6] & 0xFF) == 0x1A && (header[7] & 0xFF) == 0x0A;
        boolean isWebp = header.length >= 12
                && (header[0] & 0xFF) == 0x52 && (header[1] & 0xFF) == 0x49 && (header[2] & 0xFF) == 0x46 && (header[3] & 0xFF) == 0x46
                && (header[8] & 0xFF) == 0x57 && (header[9] & 0xFF) == 0x45 && (header[10] & 0xFF) == 0x42 && (header[11] & 0xFF) == 0x50;

        if (!isJpeg && !isPng && !isWebp) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Contenido binario inválido. El archivo no corresponde a una imagen válida (JPEG, PNG o WEBP).");
        }
        if (isJpeg && !(extension.equals(".jpg") || extension.equals(".jpeg"))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Extensión no coincide con el formato binario JPEG detectado.");
        }
        if (isPng && !extension.equals(".png")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Extensión no coincide con el formato binario PNG detectado.");
        }
        if (isWebp && !extension.equals(".webp")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Extensión no coincide con el formato binario WEBP detectado.");
        }
    }

    private boolean isPdfHeader(byte[] b) {
        return b != null && b.length >= 4
                && (b[0] & 0xFF) == 0x25
                && (b[1] & 0xFF) == 0x50
                && (b[2] & 0xFF) == 0x44
                && (b[3] & 0xFF) == 0x46;
    }

    private String calculateSha256Bytes(byte[] content) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return bytesToHex(digest.digest(content));
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException("Algoritmo SHA-256 no disponible.", e);
        }
    }

    private static String bytesToHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }
}
