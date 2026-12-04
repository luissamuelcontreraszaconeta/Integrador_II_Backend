package com.exportrace.service;

import com.exportrace.dto.*;
import com.exportrace.entity.*;
import com.exportrace.entity.enums.IncidentCategory;
import com.exportrace.entity.enums.IncidentImpact;
import com.exportrace.entity.enums.WorkContinuity;
import com.exportrace.exception.ErrorResponse;
import com.exportrace.exception.GlobalExceptionHandler;
import com.exportrace.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class UatRc3ClosureServiceTest {

    @Autowired
    private LotService lotService;

    @Autowired
    private DocumentService documentService;

    @Autowired
    private IncidentService incidentService;

    @Autowired
    private LotRepository lotRepository;

    @Autowired
    private ColdChainRecordRepository coldChainRecordRepository;

    @Autowired
    private DocumentRepository documentRepository;

    @Autowired
    private LotHistoryRepository lotHistoryRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private RoleRepository roleRepository;

    @Autowired
    private IncidentReportRepository incidentReportRepository;

    private String uniqueSuffix;

    @BeforeEach
    void setUp() {
        uniqueSuffix = UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        ensureUser("prod_uat@exportrace.pe", "PRODUCCION");
        ensureUser("admin_uat@exportrace.pe", "ADMINISTRADOR");
        ensureUser("qa_uat@exportrace.pe", "QA");
    }

    private void ensureUser(String email, String roleName) {
        if (userRepository.findByEmail(email).isPresent()) return;
        Role role = roleRepository.findByNombre(roleName).orElseGet(() -> {
            Role r = new Role();
            r.setNombre(roleName);
            r.setDescripcion("Rol test " + roleName);
            r.setActivo(true);
            return roleRepository.save(r);
        });
        User u = new User();
        u.setNombre("Usuario " + roleName);
        u.setApellido("UAT");
        u.setEmail(email);
        u.setPasswordHash("hashed");
        u.setRole(role);
        u.setActivo(true);
        userRepository.save(u);
    }

    private CreateLotRequest buildSampleCreateRequest(String code) {
        CreateLotRequest req = new CreateLotRequest();
        req.setCodigo(code);
        req.setProducto("POTA_CONGELADA_BLOCK");
        req.setEspecie("Dosidicus gigas");
        req.setCantidadEmpaques(25);
        req.setTipoEmpaque("TN");
        req.setPesoNetoKg(25000.0);
        req.setPlantaProcesamiento("Planta Paita #01");
        req.setLineaProcesamiento("Línea 01");
        req.setProveedor("Proveedor UAT");
        req.setEmbarcacion("E/P UAT");
        return req;
    }

    @Test
    void testBrUat02And03_CreateLot_DoesNotGenerateSyntheticTemperatureOrDocuments() {
        String code = "EXP-UAT-CLEAN-" + uniqueSuffix;
        LotDTO created = lotService.createLot(buildSampleCreateRequest(code), "prod_uat@exportrace.pe");
        Long lotId = Long.valueOf(created.getId());

        assertNotNull(created.getId());
        assertEquals(0, created.getColdChainLogs().size(),
                "BR-UAT-02: Un lote nuevo no debe tener lecturas térmicas sintéticas (-22.5°C).");
        assertEquals(0, coldChainRecordRepository.findByLoteIdOrderByFechaHoraDesc(lotId).size());

        assertEquals(0, created.getDocuments().size(),
                "BR-UAT-03: Un lote nuevo no debe tener documentos ficticios autogenerados.");
        assertEquals(0, documentRepository.findByLoteId(lotId).size());
    }

    @Test
    void testBrUat03_LotDocumentDTO_NeverReturnsHardcodedFakeSize() {
        LotDTO created = lotService.createLot(buildSampleCreateRequest("EXP-UAT-DTO-" + uniqueSuffix), "prod_uat@exportrace.pe");
        Lot lot = lotRepository.findById(Long.valueOf(created.getId())).orElseThrow();
        Document legacyDoc = new Document("legacy.pdf", "DECLARACION_JURADA", "/documents/legacy.pdf", "Sistema", lot);
        legacyDoc.setFileSize(0L);
        legacyDoc.setFilePath(null);

        LotDocumentDTO dto = new LotDocumentDTO(legacyDoc);
        assertEquals("Sin archivo", dto.getSize());
        assertFalse(dto.isHasPhysicalFile());
        assertNull(dto.getDownloadUrl());
    }

    @Test
    void testBrUat01_CancelLot_LifecycleAndRoleGuards() {
        LotDTO created = lotService.createLot(buildSampleCreateRequest("EXP-UAT-CANC-" + uniqueSuffix), "prod_uat@exportrace.pe");
        Long lotId = Long.valueOf(created.getId());

        // Motivo muy corto rechazado (400)
        ResponseStatusException shortReasonEx = assertThrows(ResponseStatusException.class, () ->
                lotService.cancelLot(lotId, new CancelLotRequest("Muy corto", created.getVersion()), "prod_uat@exportrace.pe"));
        assertEquals(HttpStatus.BAD_REQUEST, shortReasonEx.getStatusCode());

        // Rol QA no autorizado (403)
        ResponseStatusException qaEx = assertThrows(ResponseStatusException.class, () ->
                lotService.cancelLot(lotId, new CancelLotRequest("Motivo válido suficientemente descriptivo", created.getVersion()), "qa_uat@exportrace.pe"));
        assertEquals(HttpStatus.FORBIDDEN, qaEx.getStatusCode());

        // Anulación válida por PRODUCCION en estado REGISTERED
        LotDTO cancelled = lotService.cancelLot(
                lotId,
                new CancelLotRequest("Error de digitación de especie antes de inspección QA.", created.getVersion()),
                "prod_uat@exportrace.pe"
        );
        assertEquals("CANCELLED", cancelled.getStatus());

        // El registro físico se conserva intacto en BD + historial registrado
        assertTrue(lotRepository.findById(lotId).isPresent());
        List<LotHistory> history = lotHistoryRepository.findByLoteIdOrderByFechaCambioDesc(lotId);
        assertTrue(history.stream().anyMatch(h -> "CANCELLED".equals(h.getEstadoNuevo()) && h.getComentario().contains("Error de digitación")));

        // No se puede volver a anular ni editar un lote CANCELLED (409)
        ResponseStatusException doubleCancel = assertThrows(ResponseStatusException.class, () ->
                lotService.cancelLot(lotId, new CancelLotRequest("Intento duplicado de anulación lógica.", cancelled.getVersion()), "admin_uat@exportrace.pe"));
        assertEquals(HttpStatus.CONFLICT, doubleCancel.getStatusCode());

        UpdateLotRequest editReq = new UpdateLotRequest();
        editReq.setVersion(cancelled.getVersion());
        editReq.setPesoNetoKg(1200.0);
        ResponseStatusException editCancelled = assertThrows(ResponseStatusException.class, () ->
                lotService.updateLot(lotId, editReq, "admin_uat@exportrace.pe"));
        assertEquals(HttpStatus.CONFLICT, editCancelled.getStatusCode());
    }

    @Test
    void testBrUat01_CancelLot_BlocksReadyForDispatchAndProductionPostQa() {
        LotDTO created = lotService.createLot(buildSampleCreateRequest("EXP-UAT-BLK-" + uniqueSuffix), "prod_uat@exportrace.pe");
        Lot entity = lotRepository.findById(Long.valueOf(created.getId())).orElseThrow();

        // READY_FOR_DISPATCH debe bloquear anulación incluso para ADMINISTRADOR
        entity.setEstado(LotStatus.READY_FOR_DISPATCH.name());
        lotRepository.save(entity);

        ResponseStatusException blocked = assertThrows(ResponseStatusException.class, () ->
                lotService.cancelLot(entity.getId(), new CancelLotRequest("Intento de anulación en lote listo para despacho.", null), "admin_uat@exportrace.pe"));
        assertEquals(HttpStatus.CONFLICT, blocked.getStatusCode());

        // OBSERVED bloquea PRODUCCION (403) pero permite ADMINISTRADOR
        entity.setEstado(LotStatus.OBSERVED.name());
        lotRepository.save(entity);

        ResponseStatusException prodBlocked = assertThrows(ResponseStatusException.class, () ->
                lotService.cancelLot(entity.getId(), new CancelLotRequest("Intento de anulación por producción post-QA.", null), "prod_uat@exportrace.pe"));
        assertEquals(HttpStatus.FORBIDDEN, prodBlocked.getStatusCode());

        LotDTO adminCancelled = lotService.cancelLot(entity.getId(), new CancelLotRequest("Anulación administrativa justificada post observación.", null), "admin_uat@exportrace.pe");
        assertEquals("CANCELLED", adminCancelled.getStatus());
    }

    @Test
    void testBrUat04_UploadAndDownloadDocumentById_SuccessAndMissingPhysicalFileReturns404() throws Exception {
        LotDTO created = lotService.createLot(buildSampleCreateRequest("EXP-UAT-DOC-" + uniqueSuffix), "prod_uat@exportrace.pe");
        Long lotId = Long.valueOf(created.getId());
        byte[] pdfBytes = "%PDF-1.4\n%ExporTrace UAT Test Document\n%%EOF".getBytes(StandardCharsets.UTF_8);
        MockMultipartFile pdfFile = new MockMultipartFile("file", "declaracion_origen.pdf", "application/pdf", pdfBytes);

        LotDocumentDTO uploaded = documentService.uploadDocumentFile(
                lotId, pdfFile, "DECLARACION_JURADA", "prod_uat@exportrace.pe", "PRODUCCION"
        );

        assertTrue(uploaded.isHasPhysicalFile());
        assertNotNull(uploaded.getDownloadUrl());
        assertTrue(uploaded.getDownloadUrl().endsWith("/download"));

        DocumentService.DocumentDownload dl = documentService.downloadDocumentById(Long.valueOf(uploaded.getId()));
        assertNotNull(dl.resource());
        assertArrayEquals(pdfBytes, dl.resource().getInputStream().readAllBytes());

        // Legacy doc without filePath must return 404 cleanly
        Lot lotEntity = lotRepository.findById(lotId).orElseThrow();
        Document noFileDoc = documentRepository.save(
                new Document("heredado.pdf", "OTRO", "/documents/heredado.pdf", "Sistema", lotEntity)
        );
        ResponseStatusException notFoundEx = assertThrows(ResponseStatusException.class, () ->
                documentService.downloadDocumentById(noFileDoc.getId()));
        assertEquals(HttpStatus.NOT_FOUND, notFoundEx.getStatusCode());
    }

    @Test
    void testBrUat07_GlobalExceptionHandler_Sanitizes500And503WithCorrelationId() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/lots/999");

        // T05: Unexpected NullPointerException -> 500 sanitized (never leaks raw exception details)
        ResponseEntity<ErrorResponse> res500 = handler.handleRuntimeException(
                new NullPointerException("Sensitive internal variable userToken was null"), req);
        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, res500.getStatusCode());
        assertNotNull(res500.getBody());
        assertEquals("INTERNAL_SERVER_ERROR", res500.getBody().getErrorCode());
        assertNotNull(res500.getBody().getCorrelationId());
        assertFalse(res500.getBody().getMessage().contains("userToken"));
        assertNotNull(res500.getHeaders().getFirst("X-Correlation-Id"));

        // T06: Database unavailable -> 503 DB_UNAVAILABLE sanitized
        ResponseEntity<ErrorResponse> res503 = handler.handleDataAccessException(
                new DataAccessResourceFailureException("Communications link failure to mysql5049.site4now.net"), req);
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, res503.getStatusCode());
        assertNotNull(res503.getBody());
        assertEquals("DB_UNAVAILABLE", res503.getBody().getErrorCode());
        assertFalse(res503.getBody().getMessage().contains("mysql5049"));
    }

    @Test
    void testBrUat07_IncidentService_IdempotencyKeyPreventsDuplicateTickets() {
        CreateIncidentRequest incReq = new CreateIncidentRequest();
        incReq.setCategory(IncidentCategory.LOTS);
        incReq.setSummary("Error idempotente UAT " + uniqueSuffix);
        incReq.setDescription("Prueba de doble envío controlado mediante cabecera X-Idempotency-Key.");
        incReq.setImpact(IncidentImpact.HIGH);
        incReq.setWorkContinuity(WorkContinuity.NO_PUEDE_CONTINUAR);

        MockHttpServletRequest httpReq = new MockHttpServletRequest("POST", "/api/incidents");
        httpReq.addHeader("X-Idempotency-Key", "idem-test-key-" + uniqueSuffix);

        long countBefore = incidentReportRepository.count();
        IncidentDTO first = incidentService.createIncident(incReq, "prod_uat@exportrace.pe", httpReq);
        IncidentDTO second = incidentService.createIncident(incReq, "prod_uat@exportrace.pe", httpReq);

        assertEquals(first.getId(), second.getId());
        assertEquals(first.getCode(), second.getCode());
        assertEquals(countBefore + 1, incidentReportRepository.count());
    }

    @Test
    void testV01_CancelLot_PendingQaAliasAndInCertificationAndDoubleCancelWithoutVersionAndAuditLogs() {
        // PENDING_QA (alias de REGISTERED) debe permitir anulación a PRODUCCION
        LotDTO created = lotService.createLot(buildSampleCreateRequest("EXP-V01-PQA-" + uniqueSuffix), "prod_uat@exportrace.pe");
        Long lotId = Long.valueOf(created.getId());
        Lot entity = lotRepository.findById(lotId).orElseThrow();
        entity.setEstado("PENDING_QA");
        lotRepository.save(entity);

        LotDTO cancelled = lotService.cancelLot(
                lotId,
                new CancelLotRequest("Anulación autorizada de lote en estado PENDING_QA por error de ingreso.", null),
                "prod_uat@exportrace.pe"
        );
        assertEquals("CANCELLED", cancelled.getStatus());

        // Doble anulación SIN version (version=null) también debe devolver 409 CONFLICT
        ResponseStatusException doubleNoVer = assertThrows(ResponseStatusException.class, () ->
                lotService.cancelLot(lotId, new CancelLotRequest("Segundo intento de anulación sin campo version.", null), "admin_uat@exportrace.pe"));
        assertEquals(HttpStatus.CONFLICT, doubleNoVer.getStatusCode());

        // IN_CERTIFICATION, CERTIFIED y DISPATCHED deben bloquear anulación con 409
        for (LotStatus blockedStatus : List.of(LotStatus.IN_CERTIFICATION, LotStatus.CERTIFIED, LotStatus.DISPATCHED)) {
            LotDTO l = lotService.createLot(buildSampleCreateRequest("EXP-V01-" + blockedStatus.name().substring(0, 4) + "-" + uniqueSuffix), "prod_uat@exportrace.pe");
            Lot e = lotRepository.findById(Long.valueOf(l.getId())).orElseThrow();
            e.setEstado(blockedStatus.name());
            lotRepository.save(e);

            ResponseStatusException ex = assertThrows(ResponseStatusException.class, () ->
                    lotService.cancelLot(e.getId(), new CancelLotRequest("Intento de anular lote en estado protegido " + blockedStatus.name(), null), "admin_uat@exportrace.pe"));
            assertEquals(HttpStatus.CONFLICT, ex.getStatusCode(), "Debe bloquear anulación en estado " + blockedStatus.name());
        }

        // READY_FOR_CERTIFICATION permite anulación a ADMINISTRADOR cuando no existe trámite SANIPES ni despacho
        LotDTO readyCert = lotService.createLot(buildSampleCreateRequest("EXP-V01-RFC-" + uniqueSuffix), "prod_uat@exportrace.pe");
        Lot rfcEntity = lotRepository.findById(Long.valueOf(readyCert.getId())).orElseThrow();
        rfcEntity.setEstado(LotStatus.READY_FOR_CERTIFICATION.name());
        lotRepository.save(rfcEntity);

        LotDTO rfcCancelled = lotService.cancelLot(
                rfcEntity.getId(),
                new CancelLotRequest("Anulación administrativa en READY_FOR_CERTIFICATION sin certificación iniciada.", null),
                "admin_uat@exportrace.pe"
        );
        assertEquals("CANCELLED", rfcCancelled.getStatus());
    }

    @Test
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    void testV04_ConcurrentIdempotency_PreventsDuplicateIncidentsAcrossParallelThreads() throws Exception {
        String sharedKey = "idem-concurrent-" + uniqueSuffix;
        CreateIncidentRequest incReq = new CreateIncidentRequest();
        incReq.setCategory(IncidentCategory.BACKEND_API);
        incReq.setSummary("Prueba de concurrencia idempotente " + uniqueSuffix);
        incReq.setDescription("Validación de reintentos concurrentes ante pérdida de respuesta HTTP.");
        incReq.setImpact(IncidentImpact.MEDIUM);
        incReq.setWorkContinuity(WorkContinuity.CONTINUA_PARCIALMENTE);

        String seededEmail = "produccion@exportrace.pe";
        java.util.concurrent.CountDownLatch startGate = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(4);
        Long createdId = null;
        try {
            java.util.List<java.util.concurrent.Future<IncidentDTO>> futures = new java.util.ArrayList<>();
            for (int i = 0; i < 4; i++) {
                futures.add(pool.submit(() -> {
                    MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/incidents");
                    req.addHeader("X-Idempotency-Key", sharedKey);
                    startGate.await();
                    return incidentService.createIncident(incReq, seededEmail, req);
                }));
            }
            startGate.countDown();

            java.util.Set<Long> returnedIds = new java.util.HashSet<>();
            java.util.Set<String> returnedCodes = new java.util.HashSet<>();
            for (java.util.concurrent.Future<IncidentDTO> f : futures) {
                IncidentDTO dto = f.get(15, java.util.concurrent.TimeUnit.SECONDS);
                assertNotNull(dto);
                returnedIds.add(dto.getId());
                returnedCodes.add(dto.getCode());
            }
            assertEquals(1, returnedIds.size(), "4 solicitudes concurrentes con la misma clave deben producir exactamente 1 incidencia.");
            assertEquals(1, returnedCodes.size());
            createdId = returnedIds.iterator().next();
        } finally {
            pool.shutdownNow();
            if (createdId != null) {
                incidentReportRepository.deleteById(createdId);
            }
        }
    }
}
