package com.exportrace.service;

import com.exportrace.dto.*;
import com.exportrace.entity.*;
import com.exportrace.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
public class ColdChainStrictQaComplianceTest {

    @Autowired private ColdChainService coldChainService;
    @Autowired private LotService lotService;
    @Autowired private LotStateMachineService stateMachineService;
    @Autowired private CertificationService certificationService;
    @Autowired private DispatchService dispatchService;
    @Autowired private DocumentService documentService;

    @Autowired private ProductRepository productRepository;
    @Autowired private LotRepository lotRepository;
    @Autowired private QualityInspectionRepository qualityInspectionRepository;
    @Autowired private SanitaryCertificationRepository certificationRepository;
    @Autowired private ColdChainRecordRepository coldChainRecordRepository;
    @Autowired private ColdChainIncidentRepository incidentRepository;
    @Autowired private LotHistoryRepository lotHistoryRepository;

    private Product frozenProduct;
    private Product customRefrigeratedProduct;
    private Lot lot;

    @BeforeEach
    void setUp() {
        frozenProduct = new Product();
        frozenProduct.setCodigo("RC4-POTA-CONG-" + System.nanoTime());
        frozenProduct.setNombre("Pota Congelada RC4");
        frozenProduct.setTipoConservacion("CONGELADO");
        frozenProduct.setTempOptimaMin(-25.0);
        frozenProduct.setTempOptimaMax(-18.0);
        frozenProduct.setTempWarningMax(-15.0);
        frozenProduct.setTempCriticaMax(-15.0);
        frozenProduct = productRepository.save(frozenProduct);

        customRefrigeratedProduct = new Product();
        customRefrigeratedProduct.setCodigo("RC4-FRESCO-" + System.nanoTime());
        customRefrigeratedProduct.setNombre("Pescado Fresco RC4");
        customRefrigeratedProduct.setTipoConservacion("REFRIGERADO");
        customRefrigeratedProduct.setTempOptimaMin(0.0);
        customRefrigeratedProduct.setTempOptimaMax(2.0);
        customRefrigeratedProduct.setTempWarningMax(4.0);
        customRefrigeratedProduct.setTempCriticaMax(4.0);
        customRefrigeratedProduct = productRepository.save(customRefrigeratedProduct);

        lot = new Lot();
        lot.setCodigo("EXP-RC4-" + System.nanoTime());
        lot.setProducto(frozenProduct);
        lot.setEstado(LotStatus.REGISTERED.name());
        lot.setPesoNetoKg(28500.0);
        lot.setCantidadEmpaques(28);
        lot.setTipoEmpaque("TN");
        lot.setQrToken("QR-RC4-" + System.nanoTime());
        lot.setFechaProduccion(LocalDate.now());
        lot = lotRepository.save(lot);
    }

    private void addMandatoryP0Docs(Lot target) {
        documentService.uploadDocumentFile(
                target.getId(),
                new MockMultipartFile("file", "dj_rc4_synth.pdf", "application/pdf", "%PDF-1.4\n%DJ\n%%EOF".getBytes(StandardCharsets.UTF_8)),
                "DECLARACION_JURADA",
                "produccion@exportrace.pe",
                "PRODUCCION"
        );
        documentService.uploadDocumentFile(
                target.getId(),
                new MockMultipartFile("file", "tp_rc4_synth.pdf", "application/pdf", "%PDF-1.4\n%TP\n%%EOF".getBytes(StandardCharsets.UTF_8)),
                "TICKET_PESAJE",
                "produccion@exportrace.pe",
                "PRODUCCION"
        );
    }

    private void addQaConforme(Lot target) {
        QualityInspection qi = new QualityInspection();
        qi.setLote(target);
        qi.setInspectorNombre("Inspector QA RC4");
        qi.setResultadoOrganoleptico("CONFORME");
        qi.setFechaInspeccion(LocalDateTime.now());
        qualityInspectionRepository.save(qi);
    }

    private void addApprovedCert(Lot target) {
        SanitaryCertification cert = new SanitaryCertification();
        cert.setLote(target);
        cert.setNumeroCertificado("SANIPES-RC4-" + System.nanoTime());
        cert.setEstado("APROBADO");
        cert.setFechaEmision(LocalDateTime.now());
        certificationRepository.save(cert);
    }

    private ColdChainRecordDTO logTemp(Lot target, double temp) {
        ColdChainRecordDTO req = new ColdChainRecordDTO();
        req.setTemperature(temp);
        req.setLocation("Camara 01");
        req.setResponsible("Inspector Lab");
        return coldChainService.addTemperatureLog(target.getId(), req, "qa@exportrace.pe", "QA");
    }

    @Test
    @DisplayName("A1-01: Secuencia exacta OBS-RC4-02 (0°C, 12°C RESOLVED, -18/-20.5/-22.6°C) -> pendiente QA hasta evaluación explícita, luego CONFORME_REMEDIATED y despacho habilitado")
    void testExactObsRc402SequenceStrictQaAndFullConsistency() {
        addQaConforme(lot);
        addMandatoryP0Docs(lot);

        // 1. 0°C -> RESOLVED por admin (sin evaluación QA aún)
        logTemp(lot, 0.0);
        ColdChainIncidentDTO inc1 = coldChainService.getIncidentsByLotId(lot.getId()).get(0);
        ResolveIncidentRequestDTO res1 = new ResolveIncidentRequestDTO(
                "Revisión técnica de compresor en cámara 01 y ajuste de válvulas.",
                "Ajuste mecánico",
                "Subsanación 1"
        );
        coldChainService.resolveIncident(Long.valueOf(inc1.getId()), res1, "admin@exportrace.pe", "ADMINISTRADOR");

        // 2. 12°C -> RESOLVED por admin
        logTemp(lot, 12.0);
        ColdChainIncidentDTO inc2 = coldChainService.getIncidentsByLotId(lot.getId()).stream()
                .filter(i -> "ACTIVE".equals(i.getStatus()))
                .findFirst()
                .orElseThrow();
        ResolveIncidentRequestDTO res2 = new ResolveIncidentRequestDTO(
                "Traslado inmediato a cámara de respaldo a -22°C y sellado térmico.",
                "Traslado cámara",
                "Subsanación 2"
        );
        coldChainService.resolveIncident(Long.valueOf(inc2.getId()), res2, "admin@exportrace.pe", "ADMINISTRADOR");

        // 3. Lecturas normales posteriores: -18.0, -20.5, -22.6
        logTemp(lot, -18.0);
        logTemp(lot, -20.5);
        logTemp(lot, -22.6);

        // REGLA ESTRICTA: Aunque ambos incidentes estén RESOLVED y haya lecturas normales, SIN evaluación QA explícita sigue BLOQUEADO
        ColdChainSummaryDTO beforeQa = coldChainService.evaluateColdChainSummary(lot.getId());
        assertEquals("PENDING_QA_EVALUATION", beforeQa.getCurrentComplianceState());
        assertFalse(beforeQa.isCompliant());
        assertFalse(beforeQa.isCertificationEligible());
        assertFalse(beforeQa.isDispatchEligible());
        assertTrue(beforeQa.isHasHistoricalCriticalReading());
        assertEquals(2, beforeQa.getHistoricalCriticalCount());
        assertTrue(beforeQa.isHasRecordedRemediationPendingQa());
        assertEquals(2, beforeQa.getRemediatedPendingQaCount());

        // Certificación debe estar bloqueada mientras falte evaluación QA explícita
        ResponseStatusException certEx = assertThrows(ResponseStatusException.class, () ->
                certificationService.requestCertification(lot.getId(), "logistica@exportrace.pe"));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, certEx.getStatusCode());

        // 4. QA evalúa FAVORABLE solo el primero -> sigue PENDING_QA_EVALUATION por el segundo
        QaEvaluateIncidentRequestDTO fav = new QaEvaluateIncidentRequestDTO(
                "FAVORABLE",
                "Verificación sanitaria QA favorable con estabilización documentada bajo -18°C.",
                false
        );
        coldChainService.evaluateIncidentByQa(Long.valueOf(inc1.getId()), fav, "qa@exportrace.pe", "QA");
        ColdChainSummaryDTO partialQa = coldChainService.evaluateColdChainSummary(lot.getId());
        assertEquals("PENDING_QA_EVALUATION", partialQa.getCurrentComplianceState());
        assertEquals(1, partialQa.getQaFavorableCount());
        assertEquals(1, partialQa.getRemediatedPendingQaCount());
        assertFalse(partialQa.isCompliant());

        // 5. QA evalúa FAVORABLE el segundo -> ahora TODAS las incidencias tienen QA FAVORABLE
        coldChainService.evaluateIncidentByQa(Long.valueOf(inc2.getId()), fav, "qa@exportrace.pe", "QA");

        ColdChainSummaryDTO afterQa = coldChainService.evaluateColdChainSummary(lot.getId());
        assertEquals("CONFORME_REMEDIATED", afterQa.getCurrentComplianceState());
        assertTrue(afterQa.isCompliant());
        assertTrue(afterQa.isCertificationEligible());
        assertTrue(afterQa.isDispatchEligible());
        assertTrue(afterQa.isHasHistoricalCriticalReading());
        assertEquals(2, afterQa.getHistoricalCriticalCount());
        assertEquals(2, afterQa.getQaFavorableCount());
        assertEquals(0, afterQa.getRemediatedPendingQaCount());

        // Flujo completo hasta READY_FOR_DISPATCH y despacho real
        certificationService.requestCertification(lot.getId(), "logistica@exportrace.pe");
        certificationService.approveCertification(lot.getId(), "SANIPES-RC4-004", "logistica@exportrace.pe");
        certificationService.enableForDispatch(lot.getId(), "logistica@exportrace.pe");

        // Verificar consistencia absoluta en LotDTO y PublicTraceabilityDTO
        LotDTO fullDto = lotService.getLotById(lot.getId());
        assertEquals("READY_FOR_DISPATCH", fullDto.getStatus());
        assertTrue(fullDto.getColdChainSummary().isCompliant());
        assertTrue(fullDto.getColdChainSummary().isDispatchEligible());
        assertEquals(true, fullDto.getValidation().get("isValidated"));
        assertTrue(fullDto.getTimeline().stream().anyMatch(t -> "COLD_CHAIN".equals(t.get("stage")) && "COMPLETED".equals(t.get("status"))));

        PublicTraceabilityDTO pub = lotService.getPublicTraceability(lot.getQrToken());
        assertEquals("CONFORME_CON_REMEDIACION", pub.getEstadoCadenaFrio());
        assertTrue(pub.getResumenCadenaFrio().contains("REMEDIACIÓN VERIFICADA POR QA"));

        // Despacho efectivo permitido
        Dispatch disp = new Dispatch();
        disp.setNumeroContenedor("MSCU-994411-0");
        disp.setPrecintoSeguridad("SEAL-RC4-004");
        disp.setPuertoDestino("Miami, USA");
        assertDoesNotThrow(() -> dispatchService.registerDispatch(lot.getId(), disp, "logistica@exportrace.pe"));
    }

    @Test
    @DisplayName("A1-02 (Negativo): Rol no autorizado (LOGISTICA / ADMINISTRADOR) no puede emitir evaluación QA -> HTTP 403")
    void testNonQaRoleCannotEvaluateIncident() {
        logTemp(lot, 2.0);
        logTemp(lot, -20.0);
        ColdChainIncidentDTO inc = coldChainService.getIncidentsByLotId(lot.getId()).get(0);
        coldChainService.resolveIncident(Long.valueOf(inc.getId()),
                new ResolveIncidentRequestDTO("Subsanación operativa completa en cámara frigorífica.", "Ajuste", null),
                "admin@exportrace.pe", "ADMINISTRADOR");

        QaEvaluateIncidentRequestDTO eval = new QaEvaluateIncidentRequestDTO(
                "FAVORABLE",
                "Intento de evaluación sanitaria sin rol QA autorizado.",
                false
        );

        ResponseStatusException exAdmin = assertThrows(ResponseStatusException.class, () ->
                coldChainService.evaluateIncidentByQa(Long.valueOf(inc.getId()), eval, "admin@exportrace.pe", "ADMINISTRADOR"));
        assertEquals(HttpStatus.FORBIDDEN, exAdmin.getStatusCode());

        ResponseStatusException exLog = assertThrows(ResponseStatusException.class, () ->
                coldChainService.evaluateIncidentByQa(Long.valueOf(inc.getId()), eval, "logistica@exportrace.pe", "LOGISTICA"));
        assertEquals(HttpStatus.FORBIDDEN, exLog.getStatusCode());
    }

    @Test
    @DisplayName("A1-03 (Negativo): QA NO puede aprobar FAVORABLE sin lectura NORMAL posterior a la desviación -> HTTP 422")
    void testQaCannotApproveWithoutSubsequentNormalReading() {
        logTemp(lot, 5.0);
        ColdChainIncidentDTO inc = coldChainService.getIncidentsByLotId(lot.getId()).get(0);
        coldChainService.resolveIncident(Long.valueOf(inc.getId()),
                new ResolveIncidentRequestDTO("Revisión de sensor y compresor sin medición posterior todavía.", "Revisión", null),
                "qa@exportrace.pe", "QA");

        QaEvaluateIncidentRequestDTO eval = new QaEvaluateIncidentRequestDTO(
                "FAVORABLE",
                "Intento de aprobación sin lectura térmica estabilizada posterior.",
                false
        );
        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () ->
                coldChainService.evaluateIncidentByQa(Long.valueOf(inc.getId()), eval, "qa@exportrace.pe", "QA"));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, ex.getStatusCode());
        assertTrue(ex.getReason().contains("lectura NORMAL posterior"));
    }

    @Test
    @DisplayName("A1-04 (Negativo): Evaluación QA DESFAVORABLE mantiene bloqueo y opcionalmente rechaza lote vía máquina de estados")
    void testQaUnfavorableBlocksAndOptionalRejectsLot() {
        addQaConforme(lot);
        addMandatoryP0Docs(lot);
        addApprovedCert(lot);
        lot.setEstado(LotStatus.CERTIFIED.name());
        lotRepository.save(lot);

        logTemp(lot, 8.0); // Pasa a OBSERVED vía máquina de estados
        logTemp(lot, -20.0);

        ColdChainIncidentDTO inc = coldChainService.getIncidentsByLotId(lot.getId()).get(0);
        coldChainService.resolveIncident(Long.valueOf(inc.getId()),
                new ResolveIncidentRequestDTO("Cámara reestabilizada tras corte eléctrico prolongado.", "Reestabilización", null),
                "logistica@exportrace.pe", "LOGISTICA");

        // Evaluación QA DESFAVORABLE sin rechazo definitivo aún -> sigue OBSERVED y bloqueado
        QaEvaluateIncidentRequestDTO unfav = new QaEvaluateIncidentRequestDTO(
                "DESFAVORABLE",
                "Evaluación QA desfavorable: exposición prolongada a +8°C comprometió la cadena de frío.",
                false
        );
        coldChainService.evaluateIncidentByQa(Long.valueOf(inc.getId()), unfav, "qa@exportrace.pe", "QA");

        ColdChainSummaryDTO summary = coldChainService.evaluateColdChainSummary(lot.getId());
        assertEquals("QA_UNFAVORABLE", summary.getCurrentComplianceState());
        assertTrue(summary.isHasQaUnfavorable());
        assertFalse(summary.isDispatchEligible());
        assertThrows(ResponseStatusException.class, () -> stateMachineService.validateCanBeReadyForDispatch(lot));

        // Evaluación QA DESFAVORABLE con rejectLot=true -> transiciona a REJECTED con LotHistory
        QaEvaluateIncidentRequestDTO unfavReject = new QaEvaluateIncidentRequestDTO(
                "DESFAVORABLE",
                "Rechazo sanitario definitivo del lote por ruptura irreversible de cadena de frío.",
                true
        );
        coldChainService.evaluateIncidentByQa(Long.valueOf(inc.getId()), unfavReject, "qa@exportrace.pe", "QA");
        Lot rejectedLot = lotRepository.findById(lot.getId()).orElseThrow();
        assertEquals(LotStatus.REJECTED.name(), rejectedLot.getEstado());
        assertTrue(lotHistoryRepository.findByLoteIdOrderByFechaCambioDesc(lot.getId()).stream()
                .anyMatch(h -> "REJECTED".equals(h.getEstadoNuevo())));
    }

    @Test
    @DisplayName("A1-05 (Avanzado): Error de digitación rectificado preserva lectura original INMUTABLE y tras QA FAVORABLE llega a CONFORME_RECTIFIED")
    void testDataEntryErrorRectifiedKeepsOriginalImmutableAndRequiresQaApproval() {
        addQaConforme(lot);
        addMandatoryP0Docs(lot);

        // Operador digita +18.0°C por error en lugar de -18.0°C
        ColdChainRecordDTO critRecord = logTemp(lot, 18.0);
        Long origRecordId = Long.valueOf(critRecord.getId());
        ColdChainIncidentDTO inc = coldChainService.getIncidentsByLotId(lot.getId()).get(0);

        // Rectificación auditable como DATA_ENTRY_ERROR
        ResolveIncidentRequestDTO rectReq = new ResolveIncidentRequestDTO(
                "Error de digitación: el operario omitió el signo negativo; termógrafo patrón registra -20.5°C.",
                "Verificación contra registro impreso de termógrafo calibrado",
                "Rectificación auditada"
        );
        rectReq.setIncidentCategory("DATA_ENTRY_ERROR");
        rectReq.setRectifiedTemperature(-20.5);

        ColdChainIncidentDTO resolved = coldChainService.resolveIncident(Long.valueOf(inc.getId()), rectReq, "produccion@exportrace.pe", "PRODUCCION");
        assertEquals("DATA_ENTRY_ERROR", resolved.getIncidentCategory());
        assertEquals("PENDING", resolved.getQaDisposition());

        // Verificar que la lectura original en BD es 100% INMUTABLE
        ColdChainRecord dbRecord = coldChainRecordRepository.findById(origRecordId).orElseThrow();
        assertEquals(18.0, dbRecord.getTemperaturaCelsius());
        assertEquals("CRITICAL", dbRecord.getEstadoMedicion());
        assertTrue(Boolean.TRUE.equals(dbRecord.getRectifiedAsDataEntryError()));
        assertEquals(-20.5, dbRecord.getRectifiedTemperature());
        assertNotNull(dbRecord.getRectifiedAt());

        // Antes de QA sigue bloqueado en PENDING_QA_EVALUATION
        ColdChainSummaryDTO pending = coldChainService.evaluateColdChainSummary(lot.getId());
        assertEquals("PENDING_QA_EVALUATION", pending.getCurrentComplianceState());
        assertTrue(pending.isHasRectifiedDataEntryError());
        assertEquals(1, pending.getRectifiedDataEntryErrorCount());
        assertFalse(pending.isCompliant());

        // Tras QA FAVORABLE -> CONFORME_RECTIFIED
        coldChainService.evaluateIncidentByQa(Long.valueOf(inc.getId()),
                new QaEvaluateIncidentRequestDTO("FAVORABLE", "QA contrastó termógrafo calibrado confirmando -20.5°C reales.", false),
                "qa@exportrace.pe", "QA");

        ColdChainSummaryDTO conformed = coldChainService.evaluateColdChainSummary(lot.getId());
        assertEquals("CONFORME_RECTIFIED", conformed.getCurrentComplianceState());
        assertTrue(conformed.isCompliant());
        assertTrue(conformed.isHasHistoricalCriticalReading());
        assertTrue(conformed.isHasRectifiedDataEntryError());

        PublicTraceabilityDTO pub = lotService.getPublicTraceability(lot.getQrToken());
        assertEquals("CONFORME_CON_RECTIFICACION", pub.getEstadoCadenaFrio());
    }

    @Test
    @DisplayName("A1-06 (Negativo): Registro histórico RESOLVED con qa_disposition=NULL (sin backfill) permanece PENDING_QA_EVALUATION")
    void testHistoricalResolvedWithoutQaDispositionRemainsPendingStrictOption2() {
        addQaConforme(lot);
        addMandatoryP0Docs(lot);
        addApprovedCert(lot);

        // Simular estado histórico heredado de RC.3: lectura crítica + lectura normal + incidente RESOLVED con qaDisposition=NULL
        ColdChainRecord crit = new ColdChainRecord();
        crit.setLote(lot);
        crit.setTemperaturaCelsius(12.0);
        crit.setEstadoMedicion("CRITICAL");
        crit.setFechaHora(LocalDateTime.now().minusMinutes(10));
        crit = coldChainRecordRepository.save(crit);

        ColdChainIncident legacy = new ColdChainIncident(lot, crit, 12.0, -15.0, "CONGELADO");
        legacy.setEstado("RESOLVED");
        legacy.setResueltoPor("admin@exportrace.pe");
        legacy.setFechaResolucion(LocalDateTime.now().minusMinutes(8));
        legacy.setQaDisposition(null); // Histórico sin evaluación explícita QA
        incidentRepository.save(legacy);

        ColdChainRecord norm = new ColdChainRecord();
        norm.setLote(lot);
        norm.setTemperaturaCelsius(-22.6);
        norm.setEstadoMedicion("NORMAL");
        norm.setFechaHora(LocalDateTime.now().minusMinutes(2));
        coldChainRecordRepository.save(norm);

        lot.setEstado(LotStatus.READY_FOR_DISPATCH.name());
        lotRepository.save(lot);

        ColdChainSummaryDTO summary = coldChainService.evaluateColdChainSummary(lot.getId());
        assertEquals("PENDING_QA_EVALUATION", summary.getCurrentComplianceState());
        assertFalse(summary.isCompliant());
        assertFalse(summary.isDispatchEligible());

        // Despacho bloqueado hasta revisión QA explícita
        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () ->
                stateMachineService.validateCanBeDispatched(lot));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, ex.getStatusCode());
        assertTrue(ex.getReason().contains("evaluación explícita por QA"));
    }

    @Test
    @DisplayName("A1-07 (P0): Si faltan documentos P0 obligatorios, evaluación QA FAVORABLE NO avanza el lote a READY_FOR_CERTIFICATION")
    void testFavorableQaDoesNotAdvanceLotWhenOtherP0RulesUnmet() {
        addQaConforme(lot);
        // Intencionalmente SIN documentos P0 obligatorios
        lot.setEstado(LotStatus.OBSERVED.name());
        lotRepository.save(lot);

        logTemp(lot, 0.0);
        logTemp(lot, -21.0);
        ColdChainIncidentDTO inc = coldChainService.getIncidentsByLotId(lot.getId()).get(0);
        coldChainService.resolveIncident(Long.valueOf(inc.getId()),
                new ResolveIncidentRequestDTO("Cámara estabilizada a -21°C y verificada con patrón.", "Estabilización", null),
                "qa@exportrace.pe", "QA");
        coldChainService.evaluateIncidentByQa(Long.valueOf(inc.getId()),
                new QaEvaluateIncidentRequestDTO("FAVORABLE", "Evaluación QA favorable tras estabilización térmica.", false),
                "qa@exportrace.pe", "QA");

        // Conformidad térmica es TRUE, pero el lote NO puede avanzar porque faltan documentos P0
        assertTrue(coldChainService.evaluateColdChainSummary(lot.getId()).isCompliant());
        Lot refreshed = lotRepository.findById(lot.getId()).orElseThrow();
        assertEquals(LotStatus.OBSERVED.name(), refreshed.getEstado());
    }

    @Test
    @DisplayName("A1-08 (Avanzado): Evaluación dinámica contra perfil térmico del producto REFRIGERADO (0..2°C óptimo, 2..4°C warning, >4°C crítico)")
    void testDynamicProductThermalProfileThresholds() {
        assertEquals("NORMAL", coldChainService.evaluateTemperatureStatus(customRefrigeratedProduct, 1.5));
        assertEquals("WARNING", coldChainService.evaluateTemperatureStatus(customRefrigeratedProduct, 3.0));
        assertEquals("CRITICAL", coldChainService.evaluateTemperatureStatus(customRefrigeratedProduct, 5.0));
        assertEquals(4.0, coldChainService.resolveCriticalLimit(customRefrigeratedProduct));

        // Lote con última lectura en WARNING no es conforme para despacho
        Lot freshLot = new Lot();
        freshLot.setCodigo("EXP-FRESCO-" + System.nanoTime());
        freshLot.setProducto(customRefrigeratedProduct);
        freshLot.setEstado(LotStatus.REGISTERED.name());
        freshLot.setPesoNetoKg(5000.0);
        freshLot.setQrToken("QR-FRESCO-" + System.nanoTime());
        freshLot.setFechaProduccion(LocalDate.now());
        freshLot = lotRepository.save(freshLot);

        logTemp(freshLot, 3.2);
        ColdChainSummaryDTO warnSummary = coldChainService.evaluateColdChainSummary(freshLot.getId());
        assertEquals("WARNING_ACTIVE", warnSummary.getCurrentComplianceState());
        assertFalse(warnSummary.isCompliant());
        assertEquals(2.0, warnSummary.getThermalProfile().getOptimalMax());
        assertEquals(4.0, warnSummary.getThermalProfile().getCriticalMax());
    }
}
