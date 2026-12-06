package com.exportrace.service.impl;

import com.exportrace.service.FileStorageService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;
import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class S3CompatibleFileStorageServiceTest {

    @Mock
    private S3Client s3Client;

    private S3CompatibleFileStorageService storageService;

    @BeforeEach
    void setUp() {
        storageService = new S3CompatibleFileStorageService(s3Client, "exportrace-test-bucket", "exportrace");
    }

    @Test
    void testStoreAndVerifyValidPngEvidence() {
        byte[] pngBytes = new byte[]{
                (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
                0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52
        };
        MockMultipartFile file = new MockMultipartFile("file", "muestra_qa.png", "image/png", pngBytes);

        when(s3Client.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
                .thenReturn(PutObjectResponse.builder().build());

        FileStorageService.StoredFile stored = storageService.storeEvidence(file, "evidence/lot_10");

        assertNotNull(stored.sha256());
        assertEquals(64, stored.sha256().length());
        assertTrue(stored.relativeStoragePath().startsWith("evidence/lot_10/"));

        ArgumentCaptor<PutObjectRequest> reqCaptor = ArgumentCaptor.forClass(PutObjectRequest.class);
        verify(s3Client).putObject(reqCaptor.capture(), any(RequestBody.class));
        assertEquals("exportrace-test-bucket", reqCaptor.getValue().bucket());
        assertEquals("exportrace/" + stored.relativeStoragePath(), reqCaptor.getValue().key());
        assertEquals(stored.sha256(), reqCaptor.getValue().metadata().get("sha256"));

        when(s3Client.getObjectAsBytes(any(GetObjectRequest.class)))
                .thenReturn(ResponseBytes.fromByteArray(GetObjectResponse.builder().build(), pngBytes));

        Resource loaded = storageService.loadFileAsResource(stored.relativeStoragePath());
        assertNotNull(loaded);
        assertTrue(storageService.verifyIntegrity(stored.relativeStoragePath(), stored.sha256()));
    }

    @Test
    void testStoreDocument_RejectsSpoofedPdfWithoutCallingS3() {
        MockMultipartFile fakePdf = new MockMultipartFile(
                "file", "fake.pdf", "application/pdf", "NOT_A_PDF_HEADER".getBytes(StandardCharsets.UTF_8)
        );

        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () ->
                storageService.storeDocument(fakePdf, "documents/lot_10"));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verify(s3Client, never()).putObject(any(PutObjectRequest.class), any(RequestBody.class));
    }

    @Test
    void testLoadFileAsResource_TranslatesNoSuchKeyTo404() {
        when(s3Client.getObjectAsBytes(any(GetObjectRequest.class)))
                .thenThrow(NoSuchKeyException.builder().message("Not found").build());

        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () ->
                storageService.loadFileAsResource("evidence/lot_10/missing.png"));

        assertEquals(HttpStatus.NOT_FOUND, ex.getStatusCode());
    }

    @Test
    void testR2Outage_SdkClientExceptionReturns503ServiceUnavailable() {
        when(s3Client.getObjectAsBytes(any(GetObjectRequest.class)))
                .thenThrow(software.amazon.awssdk.core.exception.SdkClientException.create("Unable to execute HTTP request: Connect timed out"));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () ->
                storageService.loadFileAsResource("evidence/lot_10/sample.png"));

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, ex.getStatusCode());
    }

    // -------------------------------------------------------------------------
    // OBS-RC3-03: Validación preventiva del endpoint S3 / Cloudflare R2
    // -------------------------------------------------------------------------
    @Test
    void testValidateEndpoint_AcceptsCloudflareAccountAndLabEndpoints() {
        var r2 = S3CompatibleFileStorageService.validateAndNormalizeEndpoint(
                "https://sampleaccount123.r2.cloudflarestorage.com/", "exportrace-test-files");
        assertEquals("https://sampleaccount123.r2.cloudflarestorage.com", r2.toString());

        var labOutage = S3CompatibleFileStorageService.validateAndNormalizeEndpoint(
                "https://127.0.0.1:19999", "exportrace-test-files");
        assertEquals("https://127.0.0.1:19999", labOutage.toString());

        var minio = S3CompatibleFileStorageService.validateAndNormalizeEndpoint(
                "http://localhost:9000", "exportrace-test-files");
        assertEquals("http://localhost:9000", minio.toString());
    }

    @Test
    void testValidateEndpoint_RejectsBucketInR2PathAndMalformedUrisWithoutLeakingSecrets() {
        IllegalStateException r2WithBucket = assertThrows(IllegalStateException.class, () ->
                S3CompatibleFileStorageService.validateAndNormalizeEndpoint(
                        "https://secretacct999.r2.cloudflarestorage.com/exportrace-test-files", "exportrace-test-files"));
        assertTrue(r2WithBucket.getMessage().contains("Cloudflare R2"));
        assertFalse(r2WithBucket.getMessage().contains("secretacct999"), "No debe exponer el Account ID en el mensaje");

        assertThrows(IllegalStateException.class, () ->
                S3CompatibleFileStorageService.validateAndNormalizeEndpoint("https://", "exportrace-test-files"));
        assertThrows(IllegalStateException.class, () ->
                S3CompatibleFileStorageService.validateAndNormalizeEndpoint("ftp://example.com", "exportrace-test-files"));
        assertThrows(IllegalStateException.class, () ->
                S3CompatibleFileStorageService.validateAndNormalizeEndpoint("https://example.com/exportrace-test-files", "exportrace-test-files"));
        assertThrows(IllegalStateException.class, () ->
                S3CompatibleFileStorageService.validateAndNormalizeEndpoint("https://example.com?foo=bar", "exportrace-test-files"));
        assertThrows(IllegalStateException.class, () ->
                S3CompatibleFileStorageService.validateAndNormalizeEndpoint("https://example.com\n", "exportrace-test-files"));
    }
}
