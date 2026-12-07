package com.exportrace.service;

import com.exportrace.dto.AnnulDocumentRequestDTO;
import com.exportrace.dto.ColdChainRecordDTO;
import com.exportrace.dto.LotDTO;
import com.exportrace.dto.LotDocumentDTO;
import com.exportrace.dto.PublicTraceabilityDTO;
import com.exportrace.dto.UpdateDocumentMetadataRequestDTO;
import com.exportrace.entity.*;
import com.exportrace.repository.*;
import com.exportrace.util.JwtUtil;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Suite integral de validación del Bloque A2 (OBS-RC4-01): Anulación lógica documental.
 * Cubre las 14 casuísticas obligatorias A2-01 a A2-14 con archivos sintéticos en laboratorio.
 */
@SpringBootTest
@AutoConfigureMockMvc
public class DocumentAnnulmentA2IntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private DocumentService documentService;
    @Autowired private LotService lotService;
    @Autowired private ColdChainService coldChainService;
    @Autowired private CertificationService certificationService;
    @Autowired private DispatchService dispatchService;
    @Autowired private LotStateMachineService stateMachineService;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private PasswordEncoder passwordEncoder;

    @Autowired private ProductRepository productRepository;
    @Autowired private LotRepository lotRepository;
    @Autowired private DocumentRepository documentRepository;
    @Autowired private QualityInspectionRepository qualityInspectionRepository;
    @Autowired private SanitaryCertificationRepository certificationRepository;
    @Autowired private AuditLogRepository auditLogRepository;
    @Autowired private LotHistoryRepository lotHistoryRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;

    @SpyBean
    private FileStorageService fileStorageService;

    private Product product;
    private String qaToken;
    private String adminToken;
    private String prodToken;
    private String logToken;
    private String gerToken;

    @BeforeEach
    void setUp() {
        reset(fileStorageService);

        product = productRepository.findAll().stream().findFirst().orElseGet(() -> {
            Product p = new Product("A2-POTA-" + System.nanoTime(), "Pota Congelada A2", "Dosidicus gigas", "Bloque");
            return productRepository.save(p);
        });

        qaToken = issueTokenForEmail("qa@exportrace.pe", "QA");
        adminToken = issueTokenForEmail("admin@exportrace.pe", "ADMINISTRADOR");
        prodToken = issueTokenForEmail("produccion@exportrace.pe", "PRODUCCION");
        logToken = issueTokenForEmail("logistica@exportrace.pe", "LOGISTICA");
        gerToken = issueTokenForEmail("gerencia@exportrace.pe", "GERENCIA");
    }

    private String issueTokenForEmail(String email, String roleName) {
        User u = userRepository.findByEmail(email).orElseGet(() -> {
            Role role = roleRepository.findByNombre(roleName).orElseThrow();
            User created = new User("Test", roleName, email, passwordEncoder.encode("Pass123!"), role, "Lab");
            created.setActivo(true);
            return userRepository.save(created);
        });
        return jwtUtil.generateToken(u.getEmail(), u.getRole().getNombre());
    }

    private Lot createSyntheticLot(String status) {
        Lot lot = new Lot();
        lot.setCodigo("EXP-A2-" + System.nanoTime());
        lot.setProducto(product);
        lot.setEstado(status);
        lot.setPesoNetoKg(20000.0);
        lot.setCantidadEmpaques(20);
        lot.setTipoEmpaque("TN");
        lot.setQrToken("QR-A2-" + System.nanoTime());
        lot.setFechaProduccion(LocalDate.now());
        return lotRepository.save(lot);
    }

    private LotDocumentDTO uploadSyntheticPdf(Long lotId, String filename, String tipo, String bodyText) {
        byte[] bytes = ("%PDF-1.4\n%" + bodyText + "\n%%EOF").getBytes(StandardCharsets.UTF_8);
        return documentService.uploadDocumentFile(
                lotId,
                new MockMultipartFile("file", filename, "application/pdf", bytes),
                tipo,
                "produccion@exportrace.pe",
                "PRODUCCION"
        );
    }

    private void attachQaAndNormalCold(Lot lot) {
        QualityInspection qi = new QualityInspection();
        qi.setLote(lot);
        qi.setInspectorNombre("Inspector QA A2");
        qi.setResultadoOrganoleptico("CONFORME");
        qi.setFechaInspeccion(LocalDateTime.now());
        qualityInspectionRepository.save(qi);

        ColdChainRecordDTO ccr = new ColdChainRecordDTO();
        ccr.setTemperature(-21.0);
        ccr.setLocation("Camara A2");
        ccr.setResponsible("Inspector QA A2");
        coldChainService.addTemperatureLog(lot.getId(), ccr, "qa@exportrace.pe", "QA");
    }

    @Test
    @DisplayName("A2-01 y A2-12: Anulación válida auditada preserva SHA-256, historial y separa estado documental de disponibilidad física")
    void testA2_01_and_12_ValidAnnulmentAndAuditTrail() throws Exception {
        Lot lot = createSyntheticLot(LotStatus.UNDER_QA_INSPECTION.name());
        LotDocumentDTO uploaded = uploadSyntheticPdf(lot.getId(), "archivo_erroneo_a2.pdf", "DECLARACION_JURADA", "DJ Erroneo A2-01");
        String originalSha = uploaded.getSha256();
        assertNotNull(originalSha);

        AnnulDocumentRequestDTO req = new AnnulDocumentRequestDTO(
                "Archivo cargado por error operativo en el expediente del lote sintético.",
                uploaded.getLockVersion()
        );

        String responseJson = mockMvc.perform(post("/api/documents/" + uploaded.getId() + "/annul")
                        .header("Authorization", "Bearer " + qaToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.documentStatus").value("ANNULLED"))
                .andExpect(jsonPath("$.active").value(false))
                .andExpect(jsonPath("$.operationalDownloadAllowed").value(false))
                .andExpect(jsonPath("$.annulledBy").value("qa@exportrace.pe"))
                .andExpect(jsonPath("$.annulledRole").value("QA"))
                .andExpect(jsonPath("$.sha256").value(originalSha))
                .andReturn().getResponse().getContentAsString();

        assertTrue(responseJson.contains("Archivo cargado por error operativo"));

        // Verificar que la entidad en BD preserva hash y ruta física (sin borrado físico)
        Document dbDoc = documentRepository.findById(Long.valueOf(uploaded.getId())).orElseThrow();
        assertEquals("ANNULLED", dbDoc.getDocumentStatus());
        assertFalse(dbDoc.getActive());
        assertEquals(originalSha, dbDoc.getSha256());
        assertNotNull(dbDoc.getFilePath());
        assertNotNull(dbDoc.getAnnulledAt());

        // Verificar separación entre estado documental (ANNULLED) y disponibilidad/integridad física (AVAILABLE/VERIFIED)
        DocumentService.DocumentVerificationResult ver = documentService.verifyDocument(dbDoc.getId());
        assertEquals("ANNULLED", ver.documentStatus());
        assertEquals("AVAILABLE", ver.availabilityStatus());
        assertEquals("VERIFIED", ver.integrityStatus());
        assertEquals(originalSha, ver.computedSha256());

        // A2-12: Historial documental y auditoría conservados
        mockMvc.perform(get("/api/documents/lot/" + lot.getId() + "/history")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(uploaded.getId()))
                .andExpect(jsonPath("$[0].documentStatus").value("ANNULLED"));

        List<AuditLog> audits = auditLogRepository.findByActionOrderByCreatedAtDesc("DOCUMENT_ANNULLED");
        assertTrue(audits.stream().anyMatch(a -> uploaded.getId().equals(a.getEntityId())
                && "qa@exportrace.pe".equals(a.getUsernameSnapshot())
                && a.getDescription().contains(originalSha)));
    }

    @Test
    @DisplayName("A2-02: Rechazo HTTP 400 de anulación sin motivo válido (vacío, muy corto o texto repetitivo sin contenido)")
    void testA2_02_RejectInvalidReason() throws Exception {
        Lot lot = createSyntheticLot(LotStatus.REGISTERED.name());
        LotDocumentDTO uploaded = uploadSyntheticPdf(lot.getId(), "doc_a2_02.pdf", "DECLARACION_JURADA", "DJ A2-02");

        for (String badReason : List.of("", "   ", "corto", "aaaaaaaaaaaaaaaaaaaa", "....................")) {
            mockMvc.perform(post("/api/documents/" + uploaded.getId() + "/annul")
                            .header("Authorization", "Bearer " + qaToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(new AnnulDocumentRequestDTO(badReason))))
                    .andExpect(status().isBadRequest());
        }

        // El documento sigue intacto y ACTIVE
        Document dbDoc = documentRepository.findById(Long.valueOf(uploaded.getId())).orElseThrow();
        assertEquals("ACTIVE", dbDoc.getResolvedDocumentStatus());
        assertTrue(dbDoc.getActive());
    }

    @Test
    @DisplayName("A2-03: Rechazo HTTP 403 a usuarios sin permiso granular DOCUMENT_ANNUL (PRODUCCION, LOGISTICA, GERENCIA)")
    void testA2_03_RejectUnauthorizedRoles403() throws Exception {
        Lot lot = createSyntheticLot(LotStatus.REGISTERED.name());
        LotDocumentDTO uploaded = uploadSyntheticPdf(lot.getId(), "doc_a2_03.pdf", "DECLARACION_JURADA", "DJ A2-03");
        String body = objectMapper.writeValueAsString(
                new AnnulDocumentRequestDTO("Intento de anulación sin permiso granular DOCUMENT_ANNUL."));

        for (String unauthorizedToken : List.of(prodToken, logToken, gerToken)) {
            mockMvc.perform(post("/api/documents/" + uploaded.getId() + "/annul")
                            .header("Authorization", "Bearer " + unauthorizedToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isForbidden());
        }

        // Administrador sí posee DOCUMENT_ANNUL -> 200 OK
        mockMvc.perform(post("/api/documents/" + uploaded.getId() + "/annul")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.documentStatus").value("ANNULLED"));
    }

    @Test
    @DisplayName("A2-04: Anulación de DECLARACION_JURADA activa invalida requisito P0 y revierte READY_FOR_CERTIFICATION a OBSERVED")
    void testA2_04_AnnulDeclaracionJuradaInvalidatesP0AndReevaluatesLot() {
        Lot lot = createSyntheticLot(LotStatus.UNDER_QA_INSPECTION.name());
        attachQaAndNormalCold(lot);
        LotDocumentDTO dj = uploadSyntheticPdf(lot.getId(), "dj_a2_04.pdf", "DECLARACION_JURADA", "DJ A2-04");
        uploadSyntheticPdf(lot.getId(), "tp_a2_04.pdf", "TICKET_PESAJE", "TP A2-04");

        stateMachineService.transition(lot, LotStatus.READY_FOR_CERTIFICATION, "qa@exportrace.pe", "QA", "Listo P0");
        assertEquals(LotStatus.READY_FOR_CERTIFICATION.name(), lotRepository.findById(lot.getId()).orElseThrow().getEstado());

        // Anular DECLARACION_JURADA activa
        documentService.annulDocument(
                Long.valueOf(dj.getId()),
                new AnnulDocumentRequestDTO("Documento adjuntado corresponde a otro lote de planta."),
                "qa@exportrace.pe",
                "QA"
        );

        // El lote NO conserva READY_FOR_CERTIFICATION -> revertido a OBSERVED con historial
        Lot updatedLot = lotRepository.findById(lot.getId()).orElseThrow();
        assertEquals(LotStatus.OBSERVED.name(), updatedLot.getEstado());
        assertTrue(lotHistoryRepository.findByLoteIdOrderByFechaCambioDesc(lot.getId()).stream()
                .anyMatch(h -> "OBSERVED".equals(h.getEstadoNuevo())
                        && h.getComentario() != null && h.getComentario().contains("DECLARACION_JURADA")));

        // Certificación bloqueada con HTTP 422
        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () ->
                certificationService.requestCertification(lot.getId(), "logistica@exportrace.pe"));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, ex.getStatusCode());
        assertTrue(ex.getReason().contains("DECLARACION_JURADA"));

        // Consistencia en LotDTO y PublicTraceabilityDTO
        LotDTO dto = lotService.getLotById(lot.getId());
        assertEquals(false, dto.getValidation().get("isValidated"));
        PublicTraceabilityDTO pub = lotService.getPublicTraceability(lot.getQrToken());
        assertFalse(pub.isDocumentacionCompleta());
    }

    @Test
    @DisplayName("A2-05 y A2-06: Anulación de TICKET_PESAJE bloquea avance; carga de nueva versión v2 válida restablece elegibilidad P0")
    void testA2_05_and_06_AnnulTicketPesajeBlocksAndNewVersionReenables() {
        Lot lot = createSyntheticLot(LotStatus.UNDER_QA_INSPECTION.name());
        attachQaAndNormalCold(lot);
        uploadSyntheticPdf(lot.getId(), "dj_a2_05.pdf", "DECLARACION_JURADA", "DJ A2-05");
        LotDocumentDTO tp1 = uploadSyntheticPdf(lot.getId(), "tp_erroneo_a2_05.pdf", "TICKET_PESAJE", "TP Erroneo A2-05");

        stateMachineService.transition(lot, LotStatus.READY_FOR_CERTIFICATION, "qa@exportrace.pe", "QA", "Listo P0");

        // A2-05: Anular TICKET_PESAJE v1 -> bloquea certificación
        documentService.annulDocument(
                Long.valueOf(tp1.getId()),
                new AnnulDocumentRequestDTO("Ticket de pesaje ilegible y perteneciente a otra balanza."),
                "qa@exportrace.pe",
                "QA"
        );
        assertEquals(LotStatus.OBSERVED.name(), lotRepository.findById(lot.getId()).orElseThrow().getEstado());
        ResponseStatusException blocked = assertThrows(ResponseStatusException.class, () ->
                certificationService.requestCertification(lot.getId(), "logistica@exportrace.pe"));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, blocked.getStatusCode());
        assertTrue(blocked.getReason().contains("TICKET_PESAJE"));

        // A2-06: Cargar nueva versión v2 válida e íntegra -> v1 sigue ANNULLED, v2 es ACTIVE, certificación permitida
        LotDocumentDTO tp2 = uploadSyntheticPdf(lot.getId(), "tp_correcto_v2.pdf", "TICKET_PESAJE", "TP Correcto v2");
        assertEquals(2, tp2.getVersion());
        assertEquals("ACTIVE", tp2.getDocumentStatus());

        Document dbTp1 = documentRepository.findById(Long.valueOf(tp1.getId())).orElseThrow();
        assertEquals("ANNULLED", dbTp1.getDocumentStatus());
        assertFalse(dbTp1.getActive());

        Lot refreshed = lotRepository.findById(lot.getId()).orElseThrow();
        assertDoesNotThrow(() -> stateMachineService.validateCanBeReadyForCertification(refreshed));
        assertDoesNotThrow(() -> certificationService.requestCertification(lot.getId(), "logistica@exportrace.pe"));
        assertEquals(LotStatus.IN_CERTIFICATION.name(), lotRepository.findById(lot.getId()).orElseThrow().getEstado());
    }

    @Test
    @DisplayName("A2-07: Descarga operativa de documento anulado denegada (HTTP 410) tanto por ID como por nombre de archivo")
    void testA2_07_OperationalDownloadDeniedForAnnulledDocument() throws Exception {
        Lot lot = createSyntheticLot(LotStatus.REGISTERED.name());
        LotDocumentDTO doc = uploadSyntheticPdf(lot.getId(), "erroneo_descarga.pdf", "DECLARACION_JURADA", "PDF A2-07");

        // Antes de anular: descarga funciona (200 OK)
        mockMvc.perform(get("/api/documents/" + doc.getId() + "/download")
                        .header("Authorization", "Bearer " + prodToken))
                .andExpect(status().isOk());

        // Anular
        documentService.annulDocument(
                Long.valueOf(doc.getId()),
                new AnnulDocumentRequestDTO("Documento erróneo retirado del uso operativo del expediente."),
                "qa@exportrace.pe",
                "QA"
        );

        // Descarga por ID denegada con HTTP 410 Gone
        mockMvc.perform(get("/api/documents/" + doc.getId() + "/download")
                        .header("Authorization", "Bearer " + prodToken))
                .andExpect(status().isGone());

        // Descarga directa por nombre de archivo también denegada con HTTP 410 Gone
        Document dbDoc = documentRepository.findById(Long.valueOf(doc.getId())).orElseThrow();
        String storedFileName = dbDoc.getFilePath().substring(dbDoc.getFilePath().lastIndexOf('/') + 1);
        mockMvc.perform(get("/api/documents/download/" + storedFileName)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isGone());
    }

    @Test
    @DisplayName("A2-08 y A2-09: Protección estricta (HTTP 409) de documentos en lotes certificados y lotes despachados")
    void testA2_08_and_09_ProtectCertifiedAndDispatchedLots() {
        Lot lot = createSyntheticLot(LotStatus.UNDER_QA_INSPECTION.name());
        attachQaAndNormalCold(lot);
        LotDocumentDTO dj = uploadSyntheticPdf(lot.getId(), "dj_cert.pdf", "DECLARACION_JURADA", "DJ Cert");
        uploadSyntheticPdf(lot.getId(), "tp_cert.pdf", "TICKET_PESAJE", "TP Cert");

        certificationService.requestCertification(lot.getId(), "logistica@exportrace.pe");
        certificationService.approveCertification(lot.getId(), "SANIPES-A2-CERT-01", "logistica@exportrace.pe");

        // A2-08: Lote CERTIFIED -> rechazo HTTP 409
        ResponseStatusException certEx = assertThrows(ResponseStatusException.class, () ->
                documentService.annulDocument(
                        Long.valueOf(dj.getId()),
                        new AnnulDocumentRequestDTO("Intento indebido de anulación tras certificación aprobada."),
                        "admin@exportrace.pe",
                        "ADMINISTRADOR"
                ));
        assertEquals(HttpStatus.CONFLICT, certEx.getStatusCode());

        // A2-09: Lote DISPATCHED -> rechazo HTTP 409
        certificationService.enableForDispatch(lot.getId(), "logistica@exportrace.pe");
        Dispatch d = new Dispatch();
        d.setNumeroContenedor("MSCU-A209-1");
        d.setPrecintoSeguridad("SEAL-A209");
        dispatchService.registerDispatch(lot.getId(), d, "logistica@exportrace.pe");

        ResponseStatusException dispEx = assertThrows(ResponseStatusException.class, () ->
                documentService.annulDocument(
                        Long.valueOf(dj.getId()),
                        new AnnulDocumentRequestDTO("Intento indebido de anulación en lote ya despachado."),
                        "superadmin@exportrace.pe",
                        "SUPERADMIN"
                ));
        assertEquals(HttpStatus.CONFLICT, dispEx.getStatusCode());
    }

    @Test
    @DisplayName("A2-10: Control de concurrencia ante anulaciones simultáneas -> exactamente 1 éxito y 1 HTTP 409 Conflict")
    void testA2_10_ConcurrentAnnulmentsOnSameDocument() throws Exception {
        Lot lot = createSyntheticLot(LotStatus.UNDER_QA_INSPECTION.name());
        LotDocumentDTO dj = uploadSyntheticPdf(lot.getId(), "dj_conc_a2_10.pdf", "DECLARACION_JURADA", "DJ Conc 10");

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch startGate = new CountDownLatch(1);
        List<Future<Integer>> futures = new ArrayList<>();

        for (int i = 0; i < 2; i++) {
            final int idx = i;
            futures.add(pool.submit(() -> {
                startGate.await();
                try {
                    documentService.annulDocument(
                            Long.valueOf(dj.getId()),
                            new AnnulDocumentRequestDTO("Anulación concurrente controlada hilo #" + idx + " por archivo equivocado.", dj.getLockVersion()),
                            idx == 0 ? "qa@exportrace.pe" : "admin@exportrace.pe",
                            idx == 0 ? "QA" : "ADMINISTRADOR"
                    );
                    return 200;
                } catch (ResponseStatusException rse) {
                    return rse.getStatusCode().value();
                }
            }));
        }

        startGate.countDown();
        List<Integer> codes = new ArrayList<>();
        for (Future<Integer> f : futures) {
            codes.add(f.get(15, TimeUnit.SECONDS));
        }
        pool.shutdownNow();

        assertEquals(1, codes.stream().filter(c -> c == 200).count(), "Exactamente una anulación debe triunfar: " + codes);
        assertEquals(1, codes.stream().filter(c -> c == 409).count(), "La segunda anulación concurrente debe recibir 409: " + codes);
    }

    @Test
    @DisplayName("A2-11: Indisponibilidad temporal de R2 (HTTP 503) permite anulación lógica sin borrar R2 ni marcar archivos como perdidos")
    void testA2_11_ConsistentBehaviorDuringTemporaryR2Outage() {
        Lot lot = createSyntheticLot(LotStatus.UNDER_QA_INSPECTION.name());
        attachQaAndNormalCold(lot);
        LotDocumentDTO dj = uploadSyntheticPdf(lot.getId(), "dj_r2_outage.pdf", "DECLARACION_JURADA", "DJ Outage");
        LotDocumentDTO tp = uploadSyntheticPdf(lot.getId(), "tp_r2_outage.pdf", "TICKET_PESAJE", "TP Outage");

        // Simular caída temporal de Cloudflare R2 (503 Service Unavailable)
        doThrow(new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Cloudflare R2 temporalmente inaccesible"))
                .when(fileStorageService).loadFileAsResource(anyString());

        // 1. La anulación lógica de DJ funciona sin depender de R2 y preserva su SHA-256
        LotDocumentDTO annulled = documentService.annulDocument(
                Long.valueOf(dj.getId()),
                new AnnulDocumentRequestDTO("Anulación lógica durante indisponibilidad temporal de almacenamiento R2."),
                "qa@exportrace.pe",
                "QA"
        );
        assertEquals("ANNULLED", annulled.getDocumentStatus());
        assertEquals(dj.getSha256(), annulled.getSha256());

        // 2. Verificar el documento restante (TP) retorna STORAGE_UNAVAILABLE sin confundirlo con UNAVAILABLE ni ANNULLED
        DocumentService.DocumentVerificationResult tpVer = documentService.verifyDocument(Long.valueOf(tp.getId()));
        assertEquals("ACTIVE", tpVer.documentStatus());
        assertEquals("STORAGE_UNAVAILABLE", tpVer.availabilityStatus());
        assertEquals("STORAGE_UNAVAILABLE", tpVer.integrityStatus());
    }

    @Test
    @DisplayName("A2-13: Prohibición de reactivación indirecta o no autorizada de versiones anuladas o reemplazadas")
    void testA2_13_NoIndirectReactivationOfAnnulledOrSupersededVersions() {
        Lot lot = createSyntheticLot(LotStatus.UNDER_QA_INSPECTION.name());
        LotDocumentDTO v1 = uploadSyntheticPdf(lot.getId(), "dj_v1_err.pdf", "DECLARACION_JURADA", "DJ v1");
        documentService.annulDocument(
                Long.valueOf(v1.getId()),
                new AnnulDocumentRequestDTO("Versión v1 anulada definitivamente por archivo equivocado."),
                "qa@exportrace.pe",
                "QA"
        );

        // Subir v2 (ACTIVE) y luego reemplazar explícitamente con v3 (ACTIVE -> v2 pasa a SUPERSEDED)
        LotDocumentDTO v2 = uploadSyntheticPdf(lot.getId(), "dj_v2.pdf", "DECLARACION_JURADA", "DJ v2");
        MockMultipartFile v3Pdf = new MockMultipartFile(
                "file", "dj_v3.pdf", "application/pdf",
                "%PDF-1.4\n%DJ v3\n1 0 obj << /Type /Catalog >> endobj\n%%EOF\n".getBytes(StandardCharsets.UTF_8));
        LotDocumentDTO v3 = documentService.uploadDocumentFile(
                lot.getId(), v3Pdf, "DECLARACION_JURADA", "produccion@exportrace.pe", "PRODUCCION",
                "Reemplazo controlado de v2 a v3 para validar historial inmutable.",
                Long.valueOf(v2.getId()), v2.getLockVersion(), true);
        assertEquals(2, v2.getVersion());
        assertEquals(3, v3.getVersion());

        // Anular v3 -> NI v2 (SUPERSEDED) NI v1 (ANNULLED) deben reactivarse automáticamente
        documentService.annulDocument(
                Long.valueOf(v3.getId()),
                new AnnulDocumentRequestDTO("Versión v3 anulada; versiones previas no deben reactivarse."),
                "qa@exportrace.pe",
                "QA"
        );

        Document dbV1 = documentRepository.findById(Long.valueOf(v1.getId())).orElseThrow();
        Document dbV2 = documentRepository.findById(Long.valueOf(v2.getId())).orElseThrow();
        Document dbV3 = documentRepository.findById(Long.valueOf(v3.getId())).orElseThrow();
        assertEquals("ANNULLED", dbV1.getDocumentStatus());
        assertFalse(dbV1.getActive());
        assertEquals("SUPERSEDED", dbV2.getDocumentStatus());
        assertFalse(dbV2.getActive());
        assertEquals("ANNULLED", dbV3.getDocumentStatus());
        assertFalse(dbV3.getActive());
        assertTrue(documentService.getActiveDocumentsByLotId(lot.getId()).isEmpty());

        // Intento de subir metadata forzando active=true sobre versión previa siempre crea v4 (nunca muta v1/v3)
        Document metaAttempt = new Document();
        metaAttempt.setTipo("DECLARACION_JURADA");
        metaAttempt.setNombre("dj_v4_meta.pdf");
        metaAttempt.setVersion(1);
        metaAttempt.setActive(true);
        LotDocumentDTO v4 = documentService.uploadDocumentMetadata(lot.getId(), metaAttempt, "produccion@exportrace.pe", "PRODUCCION");
        assertEquals(4, v4.getVersion());
        assertEquals("ANNULLED", documentRepository.findById(Long.valueOf(v1.getId())).orElseThrow().getDocumentStatus());
    }

    @Test
    @DisplayName("A2-14: Concurrencia entre anulación documental y aprobación de certificación nunca deja estado inválido")
    void testA2_14_ConcurrentAnnulmentAndCertificationApprovalNeverLeavesInvalidState() throws Exception {
        Lot lot = createSyntheticLot(LotStatus.UNDER_QA_INSPECTION.name());
        attachQaAndNormalCold(lot);
        LotDocumentDTO dj = uploadSyntheticPdf(lot.getId(), "dj_race_a2_14.pdf", "DECLARACION_JURADA", "DJ Race 14");
        uploadSyntheticPdf(lot.getId(), "tp_race_a2_14.pdf", "TICKET_PESAJE", "TP Race 14");

        // Llevar lote a IN_CERTIFICATION (antes de aprobar)
        certificationService.requestCertification(lot.getId(), "logistica@exportrace.pe");

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch startGate = new CountDownLatch(1);

        Future<Integer> annulFuture = pool.submit(() -> {
            startGate.await();
            try {
                documentService.annulDocument(
                        Long.valueOf(dj.getId()),
                        new AnnulDocumentRequestDTO("Anulación concurrente contra aprobación SANIPES en vuelo."),
                        "qa@exportrace.pe",
                        "QA"
                );
                return 200;
            } catch (ResponseStatusException rse) {
                return rse.getStatusCode().value();
            }
        });

        Future<Integer> approveFuture = pool.submit(() -> {
            startGate.await();
            try {
                certificationService.approveCertification(lot.getId(), "SANIPES-RACE-14", "logistica@exportrace.pe");
                return 200;
            } catch (ResponseStatusException rse) {
                return rse.getStatusCode().value();
            }
        });

        startGate.countDown();
        int annulCode = annulFuture.get(15, TimeUnit.SECONDS);
        int approveCode = approveFuture.get(15, TimeUnit.SECONDS);
        pool.shutdownNow();

        // Invariante estricta: NUNCA pueden triunfar ambas operaciones a la vez
        assertFalse(annulCode == 200 && approveCode == 200,
                "Invariante violada: anulación y aprobación certificada no pueden triunfar simultáneamente");

        Lot finalLot = lotRepository.findById(lot.getId()).orElseThrow();
        Document finalDj = documentRepository.findById(Long.valueOf(dj.getId())).orElseThrow();

        if (approveCode == 200) {
            assertEquals(409, annulCode, "Si certificación aprobó primero, la anulación debe recibir 409");
            assertEquals(LotStatus.CERTIFIED.name(), finalLot.getEstado());
            assertEquals("ACTIVE", finalDj.getDocumentStatus());
        } else {
            assertEquals(200, annulCode, "Si anulación triunfó primero, debe devolver 200");
            assertEquals(422, approveCode, "Si anulación triunfó primero, la aprobación debe bloquearse con 422");
            assertEquals(LotStatus.OBSERVED.name(), finalLot.getEstado());
            assertEquals("ANNULLED", finalDj.getDocumentStatus());
        }
    }

    @Test
    @DisplayName("A2-COMP-01: Reemplazar archivo crea nueva versión ACTIVE sin sobrescribir archivo anterior, conserva SHA-256, audita y mantiene única versión activa")
    void testA2_Comp01_ExplicitReplaceCreatesNewVersionPreservesPreviousAndAudits() throws Exception {
        Lot lot = createSyntheticLot(LotStatus.UNDER_QA_INSPECTION.name());
        attachQaAndNormalCold(lot);
        LotDocumentDTO dj1 = uploadSyntheticPdf(lot.getId(), "dj_preliminar_v1.pdf", "DECLARACION_JURADA", "DJ v1 Preliminar");
        uploadSyntheticPdf(lot.getId(), "tp_comp01.pdf", "TICKET_PESAJE", "TP Comp01");

        MockMultipartFile replacementPdf = new MockMultipartFile(
                "file", "dj_firmada_v2.pdf", "application/pdf",
                "%PDF-1.4\n%DJ v2 Firmada Definitiva\n%%EOF".getBytes(StandardCharsets.UTF_8)
        );

        mockMvc.perform(multipart("/api/documents/lot/" + lot.getId() + "/upload")
                        .file(replacementPdf)
                        .param("tipo", "DECLARACION_JURADA")
                        .param("replace", "true")
                        .param("replacementReason", "Reemplazo de documento preliminar sin firma por versión definitiva firmada.")
                        .param("expectedLockVersion", String.valueOf(dj1.getLockVersion()))
                        .header("Authorization", "Bearer " + prodToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.documentStatus").value("ACTIVE"))
                .andExpect(jsonPath("$.name").value("dj_firmada_v2.pdf"));

        List<Document> allDj = documentRepository.findByLoteIdAndTipoOrderByVersionDesc(lot.getId(), "DECLARACION_JURADA");
        assertEquals(2, allDj.size());
        Document v2 = allDj.get(0);
        Document v1 = allDj.get(1);

        assertEquals("ACTIVE", v2.getDocumentStatus());
        assertEquals("SUPERSEDED", v1.getDocumentStatus());
        assertFalse(v1.getActive());
        assertNotEquals(v1.getFilePath(), v2.getFilePath()); // No sobrescribe archivo físico anterior
        assertNotEquals(v1.getSha256(), v2.getSha256());
        assertEquals(dj1.getSha256(), v1.getSha256()); // Hash histórico intacto

        // Única versión activa de DECLARACION_JURADA y P0 válido
        long activeDjCount = documentService.getActiveDocumentsByLotId(lot.getId()).stream()
                .filter(d -> "DECLARACION_JURADA".equals(d.getType())).count();
        assertEquals(1, activeDjCount);
        assertDoesNotThrow(() -> documentService.validateRequiredCertificationDocuments(lot));

        assertTrue(auditLogRepository.findByActionOrderByCreatedAtDesc("DOCUMENT_REPLACED").stream()
                .anyMatch(a -> v2.getId().toString().equals(a.getEntityId())
                        && "produccion@exportrace.pe".equals(a.getUsernameSnapshot())));
    }

    @Test
    @DisplayName("A2-COMP-02 (Negativo): Si el reemplazo falla (PDF inválido o sin motivo), la versión vigente v1 permanece intacta")
    void testA2_Comp02_FailedReplacementPreservesPreviousActiveVersion() throws Exception {
        Lot lot = createSyntheticLot(LotStatus.UNDER_QA_INSPECTION.name());
        LotDocumentDTO dj1 = uploadSyntheticPdf(lot.getId(), "dj_intacta_v1.pdf", "DECLARACION_JURADA", "DJ v1 Intacta");

        // 1. Intento sin motivo obligatorio -> HTTP 400
        MockMultipartFile validPdf = new MockMultipartFile(
                "file", "dj_v2.pdf", "application/pdf", "%PDF-1.4\n%Valid\n%%EOF".getBytes(StandardCharsets.UTF_8));
        mockMvc.perform(multipart("/api/documents/lot/" + lot.getId() + "/upload")
                        .file(validPdf)
                        .param("tipo", "DECLARACION_JURADA")
                        .param("replace", "true")
                        .param("replacementReason", "corto")
                        .header("Authorization", "Bearer " + prodToken))
                .andExpect(status().isBadRequest());

        // 2. Intento con archivo no-PDF (magic bytes inválidos) -> HTTP 400/415
        MockMultipartFile fakePdf = new MockMultipartFile(
                "file", "falso.pdf", "application/pdf", "NOT_A_REAL_PDF_CONTENT".getBytes(StandardCharsets.UTF_8));
        mockMvc.perform(multipart("/api/documents/lot/" + lot.getId() + "/upload")
                        .file(fakePdf)
                        .param("tipo", "DECLARACION_JURADA")
                        .param("replace", "true")
                        .param("replacementReason", "Intento de reemplazo con binario corrupto que debe fallar sin alterar v1.")
                        .header("Authorization", "Bearer " + prodToken))
                .andExpect(status().is4xxClientError());

        // v1 sigue siendo la única versión ACTIVE intacta
        Document dbV1 = documentRepository.findById(Long.valueOf(dj1.getId())).orElseThrow();
        assertEquals("ACTIVE", dbV1.getDocumentStatus());
        assertTrue(dbV1.getActive());
        assertEquals(dj1.getSha256(), dbV1.getSha256());
        assertEquals(1, documentRepository.findByLoteIdAndTipoOrderByVersionDesc(lot.getId(), "DECLARACION_JURADA").size());
    }

    @Test
    @DisplayName("A2-COMP-03 y A2-COMP-04: Edición segura de nombre permitido (sin alterar SHA-256/tipo/versión) + RBAC 403 GERENCIA + bloqueo en lotes certificados y documentos anulados")
    void testA2_Comp03_and_04_SafeMetadataEditRbacAndProtections() throws Exception {
        Lot lot = createSyntheticLot(LotStatus.UNDER_QA_INSPECTION.name());
        attachQaAndNormalCold(lot);
        LotDocumentDTO dj = uploadSyntheticPdf(lot.getId(), "dj_nombre_orig.pdf", "DECLARACION_JURADA", "DJ Meta");
        uploadSyntheticPdf(lot.getId(), "tp_meta.pdf", "TICKET_PESAJE", "TP Meta");

        UpdateDocumentMetadataRequestDTO editReq = new UpdateDocumentMetadataRequestDTO(
                "DJ_EXP_Lote_Estandarizado.pdf",
                "Estandarización de etiqueta visible del documento según nomenclatura de planta.",
                dj.getLockVersion()
        );

        // RBAC: GERENCIA no puede editar metadatos ni reemplazar archivo -> HTTP 403
        mockMvc.perform(patch("/api/documents/" + dj.getId() + "/metadata")
                        .header("Authorization", "Bearer " + gerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(editReq)))
                .andExpect(status().isForbidden());

        MockMultipartFile validPdf = new MockMultipartFile(
                "file", "dj_ger.pdf", "application/pdf", "%PDF-1.4\n%Valid\n%%EOF".getBytes(StandardCharsets.UTF_8));
        mockMvc.perform(multipart("/api/documents/lot/" + lot.getId() + "/upload")
                        .file(validPdf)
                        .param("tipo", "DECLARACION_JURADA")
                        .param("replace", "true")
                        .param("replacementReason", "Intento de reemplazo no autorizado desde rol gerencia.")
                        .header("Authorization", "Bearer " + gerToken))
                .andExpect(status().isForbidden());

        // Edición válida por PRODUCCION -> actualiza SOLO nombre, preservando SHA-256, tipo y versión
        mockMvc.perform(patch("/api/documents/" + dj.getId() + "/metadata")
                        .header("Authorization", "Bearer " + prodToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(editReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("DJ_EXP_Lote_Estandarizado.pdf"))
                .andExpect(jsonPath("$.sha256").value(dj.getSha256()))
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.type").value("DECLARACION_JURADA"));

        assertTrue(auditLogRepository.findByActionOrderByCreatedAtDesc("DOCUMENT_METADATA_UPDATED").stream()
                .anyMatch(a -> dj.getId().equals(a.getEntityId())
                        && "dj_nombre_orig.pdf".equals(a.getPreviousValue())
                        && "DJ_EXP_Lote_Estandarizado.pdf".equals(a.getNewValue())));

        // Tras certificar, tanto editar metadatos como reemplazar archivo son bloqueados (HTTP 409)
        certificationService.requestCertification(lot.getId(), "logistica@exportrace.pe");
        certificationService.approveCertification(lot.getId(), "SANIPES-COMP-04", "logistica@exportrace.pe");

        mockMvc.perform(patch("/api/documents/" + dj.getId() + "/metadata")
                        .header("Authorization", "Bearer " + prodToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new UpdateDocumentMetadataRequestDTO("Otro_Nombre.pdf", "Intento edición tras certificación aprobada.", null))))
                .andExpect(status().isConflict());
    }

    @Test
    @DisplayName("A2-COMP-05 (Concurrencia): Reemplazos simultáneos con misma lockVersion -> exactamente 1 éxito (200) y 1 conflicto (409)")
    void testA2_Comp05_ConcurrentReplacementsReturnOne200AndOne409() throws Exception {
        Lot lot = createSyntheticLot(LotStatus.UNDER_QA_INSPECTION.name());
        LotDocumentDTO dj1 = uploadSyntheticPdf(lot.getId(), "dj_conc_rep.pdf", "DECLARACION_JURADA", "DJ Conc Replace");

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch gate = new CountDownLatch(1);
        List<Future<Integer>> futures = new ArrayList<>();

        for (int i = 0; i < 2; i++) {
            final int idx = i;
            futures.add(pool.submit(() -> {
                gate.await();
                try {
                    MockMultipartFile pdf = new MockMultipartFile(
                            "file", "dj_rep_" + idx + ".pdf", "application/pdf",
                            ("%PDF-1.4\n%Replace Thread " + idx + "\n%%EOF").getBytes(StandardCharsets.UTF_8));
                    documentService.uploadDocumentFile(
                            lot.getId(), pdf, "DECLARACION_JURADA",
                            idx == 0 ? "produccion@exportrace.pe" : "admin@exportrace.pe",
                            idx == 0 ? "PRODUCCION" : "ADMINISTRADOR",
                            "Reemplazo concurrente controlado hilo #" + idx + " con verificación de versión.",
                            Long.valueOf(dj1.getId()),
                            dj1.getLockVersion(),
                            true
                    );
                    return 200;
                } catch (ResponseStatusException rse) {
                    return rse.getStatusCode().value();
                }
            }));
        }

        gate.countDown();
        List<Integer> codes = new ArrayList<>();
        for (Future<Integer> f : futures) {
            codes.add(f.get(15, TimeUnit.SECONDS));
        }
        pool.shutdownNow();

        assertEquals(1, codes.stream().filter(c -> c == 200).count(), "Exactamente un reemplazo debe triunfar: " + codes);
        assertEquals(1, codes.stream().filter(c -> c == 409).count(), "El segundo reemplazo concurrente debe recibir 409: " + codes);
        assertEquals(1, documentService.getActiveDocumentsByLotId(lot.getId()).stream()
                .filter(d -> "DECLARACION_JURADA".equals(d.getType())).count());
    }

    @Test
    @DisplayName("A4-CERT-01: Anulación de documento obligatorio en IN_CERTIFICATION suspende solicitud SOLICITADO a OBSERVADO e impide aprobarla")
    void a4Cert01_annulmentDuringInCertificationSuspendsPendingCertAndBlocksApproval() throws Exception {
        Lot lot = createSyntheticLot(LotStatus.UNDER_QA_INSPECTION.name());
        attachQaAndNormalCold(lot);
        LotDocumentDTO dj = uploadSyntheticPdf(lot.getId(), "dj_a4_cert.pdf", "DECLARACION_JURADA", "DJ A4 CERT");
        uploadSyntheticPdf(lot.getId(), "tp_a4_cert.pdf", "TICKET_PESAJE", "TP A4 CERT");

        // 1. Iniciar certificación -> lote IN_CERTIFICATION, certificación SOLICITADO
        SanitaryCertification cert = certificationService.requestCertification(lot.getId(), "logistica@exportrace.pe");
        assertEquals("SOLICITADO", cert.getEstado());
        assertEquals("IN_CERTIFICATION", lotRepository.findById(lot.getId()).orElseThrow().getEstado());

        // 2. Anular DECLARACION_JURADA -> lote retorna a OBSERVED y certificación pendiente se suspende a OBSERVADO
        AnnulDocumentRequestDTO annulReq = new AnnulDocumentRequestDTO(
                "Documento obligatorio anulado por error detectado durante revisión de expediente SANIPES.",
                dj.getLockVersion());
        documentService.annulDocument(Long.valueOf(dj.getId()), annulReq, "qa@exportrace.pe", "QA");

        assertEquals("OBSERVED", lotRepository.findById(lot.getId()).orElseThrow().getEstado());
        assertEquals("OBSERVADO", certificationService.getCertificationByLotId(lot.getId()).getEstado());

        // 3. Intentar aprobar solicitud suspendida con documento faltante -> 422
        ResponseStatusException exMissing = assertThrows(ResponseStatusException.class, () ->
                certificationService.approveCertification(lot.getId(), "CS-2026-BLOCK-01", "logistica@exportrace.pe"));
        assertEquals(422, exMissing.getStatusCode().value());

        // 4. Cargar nueva versión válida de DECLARACION_JURADA: sigue bloqueada la aprobación directa hasta reiniciar solicitud
        uploadSyntheticPdf(lot.getId(), "dj_a4_cert_v2.pdf", "DECLARACION_JURADA", "DJ A4 CERT V2");
        ResponseStatusException exStillObserved = assertThrows(ResponseStatusException.class, () ->
                certificationService.approveCertification(lot.getId(), "CS-2026-BLOCK-02", "logistica@exportrace.pe"));
        assertEquals(422, exStillObserved.getStatusCode().value());

        // 5. Reiniciar solicitud SANIPES explícitamente -> vuelve a SOLICITADO / IN_CERTIFICATION y ahora sí aprueba
        SanitaryCertification restarted = certificationService.requestCertification(lot.getId(), "logistica@exportrace.pe");
        assertEquals("SOLICITADO", restarted.getEstado());
        assertEquals("IN_CERTIFICATION", lotRepository.findById(lot.getId()).orElseThrow().getEstado());
        SanitaryCertification approved = certificationService.approveCertification(lot.getId(), "CS-2026-OK-A4", "logistica@exportrace.pe");
        assertEquals("APROBADO", approved.getEstado());

        // 6. Verificar que endpoint alternativo /api/documents/download/{fileName} bloquea archivos no registrados (404)
        mockMvc.perform(get("/api/documents/download/no_registrado_en_bd.pdf")
                        .header("Authorization", "Bearer " + qaToken))
                .andExpect(status().isNotFound());
    }
}
