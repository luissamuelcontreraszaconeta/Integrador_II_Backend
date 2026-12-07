package com.exportrace.service;

import com.exportrace.dto.LotDocumentDTO;
import com.exportrace.entity.*;
import com.exportrace.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/**
 * OBS-RC3-02 (Opción A aprobada):
 * Valida la regla documental P0 centralizada que exige versiones activas, físicamente disponibles
 * y con integridad SHA-256 comprobada de AMBOS tipos: DECLARACION_JURADA y TICKET_PESAJE,
 * tanto al habilitar READY_FOR_CERTIFICATION como al iniciar certificación (IN_CERTIFICATION).
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class MandatoryDocumentsP0RuleTest {

    @Autowired
    private LotRepository lotRepository;

    @Autowired
    private ProductRepository productRepository;

    @Autowired
    private QualityInspectionRepository qualityInspectionRepository;

    @Autowired
    private ColdChainRecordRepository coldChainRecordRepository;

    @Autowired
    private DocumentRepository documentRepository;

    @Autowired
    private DocumentService documentService;

    @Autowired
    private LotStateMachineService stateMachineService;

    @Autowired
    private CertificationService certificationService;

    @Autowired
    private FileStorageService realFileStorageService;

    private Lot testLot;

    private static final byte[] DJ_PDF = "%PDF-1.4\n%Declaracion Jurada Valida OBS-RC3-02\n%%EOF".getBytes(StandardCharsets.UTF_8);
    private static final byte[] TP_PDF = "%PDF-1.4\n%Ticket Pesaje Valido OBS-RC3-02\n%%EOF".getBytes(StandardCharsets.UTF_8);

    @BeforeEach
    void setUp() {
        Product product = productRepository.findAll().stream().findFirst().orElseGet(() -> {
            Product p = new Product();
            p.setCodigo("PRD-DOC-P0");
            p.setNombre("Pota P0 Docs");
            p.setTipoConservacion("CONGELADO");
            return productRepository.save(p);
        });

        testLot = new Lot();
        testLot.setCodigo("EXP-DOCP0-" + UUID.randomUUID().toString().substring(0, 6).toUpperCase());
        testLot.setProducto(product);
        testLot.setEstado(LotStatus.REGISTERED.name());
        testLot.setPesoNetoKg(24500.0);
        testLot.setTipoEmpaque("TN");
        testLot.setCantidadEmpaques(25);
        testLot.setFechaProduccion(LocalDate.now());
        testLot.setQrToken("QR-DOCP0-" + UUID.randomUUID().toString().substring(0, 8));
        testLot = lotRepository.save(testLot);

        // Precondiciones QA CONFORME y Cadena de Frío vigente para aislar la validación documental
        QualityInspection qi = new QualityInspection();
        qi.setLote(testLot);
        qi.setInspectorNombre("Dra. Quispe");
        qi.setResultadoOrganoleptico("CONFORME");
        qi.setFechaInspeccion(LocalDateTime.now());
        qualityInspectionRepository.save(qi);

        ColdChainRecord cold = new ColdChainRecord();
        cold.setLote(testLot);
        cold.setFechaHora(LocalDateTime.now());
        cold.setTemperaturaCelsius(-20.5);
        cold.setUbicacionCamara("Cámara 01");
        cold.setResponsableNombre("QA Frío");
        cold.setEstadoMedicion("NORMAL");
        coldChainRecordRepository.save(cold);
    }

    private LotDocumentDTO uploadValidDoc(String type, String filename, byte[] bytes) {
        return documentService.uploadDocumentFile(
                testLot.getId(),
                new MockMultipartFile("file", filename, "application/pdf", bytes),
                type,
                "produccion@exportrace.pe",
                "PRODUCCION"
        );
    }

    @Test
    @DisplayName("1. Sin documentos -> BLOQUEADO (422) señalando DECLARACION_JURADA y TICKET_PESAJE")
    void test01_NoDocuments_Blocked422() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> stateMachineService.validateCanBeReadyForCertification(testLot));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, ex.getStatusCode());
        assertTrue(ex.getReason().contains("DECLARACION_JURADA"));
        assertTrue(ex.getReason().contains("TICKET_PESAJE"));
    }

    @Test
    @DisplayName("2. Solo DECLARACION_JURADA -> BLOQUEADO (422) por ausencia de TICKET_PESAJE")
    void test02_OnlyDeclaracionJurada_Blocked422() {
        uploadValidDoc("DECLARACION_JURADA", "dj.pdf", DJ_PDF);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> stateMachineService.validateCanBeReadyForCertification(testLot));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, ex.getStatusCode());
        assertTrue(ex.getReason().contains("TICKET_PESAJE"));
    }

    @Test
    @DisplayName("3. Solo TICKET_PESAJE -> BLOQUEADO (422) por ausencia de DECLARACION_JURADA")
    void test03_OnlyTicketPesaje_Blocked422() {
        uploadValidDoc("TICKET_PESAJE", "pesaje.pdf", TP_PDF);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> stateMachineService.validateCanBeReadyForCertification(testLot));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, ex.getStatusCode());
        assertTrue(ex.getReason().contains("DECLARACION_JURADA"));
    }

    @Test
    @DisplayName("4. Dos documentos del mismo tipo (2x DECLARACION_JURADA) -> BLOQUEADO (422)")
    void test04_TwoDocumentsSameType_Blocked422() {
        LotDocumentDTO v1 = uploadValidDoc("DECLARACION_JURADA", "dj_v1.pdf", DJ_PDF);
        MockMultipartFile v2File = new MockMultipartFile("file", "dj_v2.pdf", "application/pdf", DJ_PDF);
        documentService.uploadDocumentFile(
                testLot.getId(), v2File, "DECLARACION_JURADA", "produccion@exportrace.pe", "PRODUCCION",
                "Reemplazo de DJ v1 por v2 para validar que falta TICKET_PESAJE.",
                Long.valueOf(v1.getId()), v1.getLockVersion(), true);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> stateMachineService.validateCanBeReadyForCertification(testLot));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, ex.getStatusCode());
        assertTrue(ex.getReason().contains("TICKET_PESAJE"));
    }

    @Test
    @DisplayName("5. Documento obligatorio inactivo (active=false) -> BLOQUEADO (422)")
    void test05_InactiveRequiredDocument_Blocked422() {
        uploadValidDoc("DECLARACION_JURADA", "dj.pdf", DJ_PDF);
        LotDocumentDTO tp = uploadValidDoc("TICKET_PESAJE", "pesaje.pdf", TP_PDF);

        Document tpEntity = documentRepository.findById(Long.valueOf(tp.getId())).orElseThrow();
        tpEntity.setActive(false);
        documentRepository.saveAndFlush(tpEntity);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> stateMachineService.validateCanBeReadyForCertification(testLot));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, ex.getStatusCode());
        assertTrue(ex.getReason().contains("TICKET_PESAJE"));
    }

    @Test
    @DisplayName("6. Archivo físico inexistente o registro ficticio -> BLOQUEADO (422)")
    void test06_MissingPhysicalFileOrSyntheticRecord_Blocked422() {
        uploadValidDoc("DECLARACION_JURADA", "dj.pdf", DJ_PDF);

        Document missingTp = new Document("legacy_pesaje.pdf", "TICKET_PESAJE", "/api/documents/download/missing.pdf", "legacy@exportrace.pe", testLot);
        missingTp.setFilePath("documents/lot_" + testLot.getId() + "/missing_nonexistent.pdf");
        missingTp.setFileSize(2048L);
        missingTp.setSha256("1111111111111111111111111111111111111111111111111111111111111111");
        missingTp.setActive(true);
        documentRepository.saveAndFlush(missingTp);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> stateMachineService.validateCanBeReadyForCertification(testLot));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, ex.getStatusCode());
        assertTrue(ex.getReason().contains("TICKET_PESAJE") && ex.getReason().contains("inexistente"));
    }

    @Test
    @DisplayName("7. Archivo corrupto (SHA-256 no coincide) -> BLOQUEADO (422)")
    void test07_CorruptedFileShaMismatch_Blocked422() {
        uploadValidDoc("DECLARACION_JURADA", "dj.pdf", DJ_PDF);
        LotDocumentDTO tp = uploadValidDoc("TICKET_PESAJE", "pesaje.pdf", TP_PDF);

        Document tpEntity = documentRepository.findById(Long.valueOf(tp.getId())).orElseThrow();
        tpEntity.setSha256("ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff");
        documentRepository.saveAndFlush(tpEntity);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> stateMachineService.validateCanBeReadyForCertification(testLot));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, ex.getStatusCode());
        assertTrue(ex.getReason().contains("comprometida"));
    }

    @Test
    @DisplayName("8. Almacenamiento R2 temporalmente inaccesible -> BLOQUEADO (503) sin marcar archivos como perdidos")
    void test08_StorageUnavailable_Returns503WithoutMarkingLost() {
        LotDocumentDTO dj = uploadValidDoc("DECLARACION_JURADA", "dj.pdf", DJ_PDF);
        LotDocumentDTO tp = uploadValidDoc("TICKET_PESAJE", "pesaje.pdf", TP_PDF);

        FileStorageService mockStorage = mock(FileStorageService.class);
        when(mockStorage.loadFileAsResource(anyString()))
                .thenThrow(new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "R2 temporalmente inaccesible"));

        ReflectionTestUtils.setField(documentService, "fileStorageService", mockStorage);
        try {
            ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                    () -> stateMachineService.validateCanBeReadyForCertification(testLot));
            assertEquals(HttpStatus.SERVICE_UNAVAILABLE, ex.getStatusCode());
            assertTrue(ex.getReason().contains("temporalmente"));

            // Confirmar que los metadatos de ambos documentos permanecen intactos y activos
            Document djAfter = documentRepository.findById(Long.valueOf(dj.getId())).orElseThrow();
            Document tpAfter = documentRepository.findById(Long.valueOf(tp.getId())).orElseThrow();
            assertTrue(djAfter.getActive());
            assertTrue(tpAfter.getActive());
            assertNotNull(djAfter.getFilePath());
            assertNotNull(tpAfter.getFilePath());
        } finally {
            ReflectionTestUtils.setField(documentService, "fileStorageService", realFileStorageService);
        }
    }

    @Test
    @DisplayName("9. Ambos documentos válidos (DECLARACION_JURADA + TICKET_PESAJE) -> READY_FOR_CERTIFICATION permitido")
    void test09_BothRequiredDocsValid_AllowsReadyForCertification() {
        uploadValidDoc("DECLARACION_JURADA", "dj.pdf", DJ_PDF);
        uploadValidDoc("TICKET_PESAJE", "pesaje.pdf", TP_PDF);

        assertDoesNotThrow(() -> stateMachineService.validateCanBeReadyForCertification(testLot));
        Lot transitioned = stateMachineService.transition(testLot, LotStatus.READY_FOR_CERTIFICATION, "qa@exportrace.pe", "QA", "QA Conforme con expediente completo");
        assertEquals(LotStatus.READY_FOR_CERTIFICATION.name(), transitioned.getEstado());
    }

    @Test
    @DisplayName("10. Revalidación al solicitar certificación: bloquea si un documento se corrompe tras READY_FOR_CERTIFICATION y permite si ambos siguen íntegros")
    void test10_RevalidationOnRequestCertification_BlocksIfCorruptedAfterReadyAndAllowsWhenValid() {
        uploadValidDoc("DECLARACION_JURADA", "dj.pdf", DJ_PDF);
        LotDocumentDTO tp = uploadValidDoc("TICKET_PESAJE", "pesaje.pdf", TP_PDF);

        // 1. Lote alcanza READY_FOR_CERTIFICATION legítimamente
        stateMachineService.transition(testLot, LotStatus.READY_FOR_CERTIFICATION, "qa@exportrace.pe", "QA", "Apto para certificación");
        assertEquals(LotStatus.READY_FOR_CERTIFICATION.name(), testLot.getEstado());

        // 2. Si TICKET_PESAJE se corrompe antes de solicitar certificación SANIPES -> debe bloquear con 422
        Document tpEntity = documentRepository.findById(Long.valueOf(tp.getId())).orElseThrow();
        String originalSha = tpEntity.getSha256();
        tpEntity.setSha256("0000000000000000000000000000000000000000000000000000000000000000");
        documentRepository.saveAndFlush(tpEntity);

        ResponseStatusException blockedOnCert = assertThrows(ResponseStatusException.class,
                () -> certificationService.requestCertification(testLot.getId(), "logistica@exportrace.pe"));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, blockedOnCert.getStatusCode());

        // 3. Restaurado el SHA-256 íntegro -> requestCertification avanza a IN_CERTIFICATION
        tpEntity.setSha256(originalSha);
        documentRepository.saveAndFlush(tpEntity);

        SanitaryCertification cert = certificationService.requestCertification(testLot.getId(), "logistica@exportrace.pe");
        assertNotNull(cert);
        assertEquals("SOLICITADO", cert.getEstado());
        Lot afterCert = lotRepository.findById(testLot.getId()).orElseThrow();
        assertEquals(LotStatus.IN_CERTIFICATION.name(), afterCert.getEstado());
    }
}
