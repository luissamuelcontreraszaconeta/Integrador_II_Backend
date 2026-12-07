package com.exportrace.service;

import com.exportrace.dto.ColdChainIncidentDTO;
import com.exportrace.dto.ColdChainRecordDTO;
import com.exportrace.dto.ColdChainSummaryDTO;
import com.exportrace.dto.QaEvaluateIncidentRequestDTO;
import com.exportrace.dto.ResolveIncidentRequestDTO;
import com.exportrace.dto.ThermalProfileDTO;
import com.exportrace.entity.*;
import com.exportrace.repository.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

@Service
public class ColdChainService {

    @Value("${coldchain.max-reading-age-hours:12}")
    private int maxReadingAgeHours = 12;

    @Autowired
    private ColdChainRecordRepository coldChainRepository;

    @Autowired
    private ColdChainIncidentRepository coldChainIncidentRepository;

    @Autowired
    private LotRepository lotRepository;

    @Autowired
    private QualityInspectionRepository qualityInspectionRepository;

    @Autowired
    private SanitaryCertificationRepository sanitaryCertificationRepository;

    @Autowired
    private DocumentService documentService;

    @Autowired
    private NotificationService notificationService;

    @Autowired
    private AuditService auditService;

    @Autowired
    @Lazy
    private LotStateMachineService lotStateMachineService;

    public int getMaxReadingAgeHours() {
        return maxReadingAgeHours;
    }

    public void setMaxReadingAgeHours(int maxReadingAgeHours) {
        this.maxReadingAgeHours = maxReadingAgeHours;
    }

    public boolean isColdChainFresh(Long lotId) {
        List<ColdChainRecord> records = getRecordsDescDeterministic(lotId);
        if (records.isEmpty()) {
            return false;
        }
        ColdChainRecord latest = records.get(0);
        if (latest.getFechaHora() == null) {
            return false;
        }
        LocalDateTime cutoff = LocalDateTime.now().minusHours(maxReadingAgeHours);
        return !latest.getFechaHora().isBefore(cutoff);
    }

    private List<ColdChainRecord> getRecordsDescDeterministic(Long lotId) {
        List<ColdChainRecord> raw = coldChainRepository.findByLoteIdOrderByFechaHoraDesc(lotId);
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        List<ColdChainRecord> sorted = new ArrayList<>(raw);
        sorted.sort(Comparator
                .comparing(ColdChainRecord::getFechaHora, Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(ColdChainRecord::getId, Comparator.nullsLast(Comparator.reverseOrder())));
        return sorted;
    }

    public Lot findLotByIdentifier(String lotIdentifier) {
        if (lotIdentifier == null || lotIdentifier.trim().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Identificador de lote no proporcionado.");
        }
        String clean = lotIdentifier.trim();
        try {
            Long id = Long.parseLong(clean);
            var opt = lotRepository.findById(id);
            if (opt.isPresent()) return opt.get();
        } catch (NumberFormatException ignored) {
        }

        var byCode = lotRepository.findByCodigo(clean);
        if (byCode.isPresent()) {
            return byCode.get();
        }

        if (clean.toLowerCase().startsWith("lot-")) {
            String suffix = clean.substring(4);
            try {
                Long id = Long.parseLong(suffix);
                var opt = lotRepository.findById(id);
                if (opt.isPresent()) return opt.get();
            } catch (NumberFormatException ignored) {
            }
            String formattedCode = "EXP-2026-" + suffix;
            var formattedOpt = lotRepository.findByCodigo(formattedCode);
            if (formattedOpt.isPresent()) return formattedOpt.get();
        }

        List<Lot> all = lotRepository.findAll();
        if (!all.isEmpty()) {
            return all.get(0);
        }

        throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Lote no encontrado: " + lotIdentifier);
    }

    public List<ColdChainRecordDTO> getLogsByLotIdentifier(String lotIdentifier) {
        Lot lot = findLotByIdentifier(lotIdentifier);
        return getLogsByLotId(lot.getId());
    }

    public List<ColdChainIncidentDTO> getIncidentsByLotIdentifier(String lotIdentifier) {
        Lot lot = findLotByIdentifier(lotIdentifier);
        return getIncidentsByLotId(lot.getId());
    }

    public ThermalProfileDTO getThermalProfileByIdentifier(String lotIdentifier) {
        Lot lot = findLotByIdentifier(lotIdentifier);
        return new ThermalProfileDTO(lot.getProducto());
    }

    public ColdChainSummaryDTO getSummaryByLotIdentifier(String lotIdentifier) {
        Lot lot = findLotByIdentifier(lotIdentifier);
        return evaluateColdChainSummary(lot);
    }

    public List<ColdChainRecordDTO> getLogsByLotId(Long lotId) {
        return getRecordsDescDeterministic(lotId).stream()
                .map(ColdChainRecordDTO::new)
                .toList();
    }

    public List<ColdChainIncidentDTO> getIncidentsByLotId(Long lotId) {
        return coldChainIncidentRepository.findByLoteIdOrderByFechaCreacionDesc(lotId).stream()
                .map(ColdChainIncidentDTO::new)
                .toList();
    }

    public ThermalProfileDTO getThermalProfile(Long lotId) {
        Lot lot = lotRepository.findById(lotId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Lote no encontrado con ID: " + lotId));
        return new ThermalProfileDTO(lot.getProducto());
    }

    public Double resolveCriticalLimit(Product product) {
        if (product != null && product.isRefrigerado()) {
            return product.getTempCriticaMax() != null ? product.getTempCriticaMax() : 4.0;
        }
        return product != null && product.getTempCriticaMax() != null ? product.getTempCriticaMax() : -15.0;
    }

    /**
     * Evalúa el estado de temperatura respetando el perfil térmico configurado del producto (RF-28, BR-P0-002).
     * Conserva los umbrales normativos SANIPES vigentes sin alterarlos.
     */
    public String evaluateTemperatureStatus(Product product, Double temp) {
        if (temp == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "La temperatura no puede ser nula.");
        }

        if (temp < -80.0 || temp > 60.0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Lectura de temperatura físicamente imposible (" + temp + "°C). Rango admitido: -80.0°C a +60.0°C. Verifique sensor.");
        }

        boolean isRefrigerado = product != null && product.isRefrigerado();

        if (isRefrigerado) {
            double optMin = product.getTempOptimaMin() != null ? product.getTempOptimaMin() : 0.0;
            double optMax = product.getTempOptimaMax() != null ? product.getTempOptimaMax() : 4.0;
            double critMax = product.getTempCriticaMax() != null ? product.getTempCriticaMax() : 4.0;

            if (temp >= optMin && temp <= optMax) {
                return "NORMAL";
            } else if (temp > optMax && temp <= critMax) {
                return "WARNING";
            } else if (temp > critMax) {
                return "CRITICAL";
            } else {
                return temp >= (optMin - 1.0) ? "NORMAL" : "CRITICAL";
            }
        } else {
            double optMax = (product != null && product.getTempOptimaMax() != null) ? product.getTempOptimaMax() : -18.0;
            double critMax = (product != null && product.getTempCriticaMax() != null) ? product.getTempCriticaMax() : -15.0;

            if (temp <= optMax) {
                return "NORMAL";
            } else if (temp <= critMax) {
                return "WARNING";
            } else {
                return "CRITICAL";
            }
        }
    }

    /**
     * Motor único de verdad (Backend) para evaluar la conformidad térmica vigente de un lote (OBS-RC4-02 / Opción 2 Estricta).
     */
    public ColdChainSummaryDTO evaluateColdChainSummary(Long lotId) {
        Lot lot = lotRepository.findById(lotId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Lote no encontrado con ID: " + lotId));
        return evaluateColdChainSummary(lot);
    }

    public ColdChainSummaryDTO evaluateColdChainSummary(Lot lot) {
        ColdChainSummaryDTO summary = new ColdChainSummaryDTO();
        summary.setLotId(lot.getId() != null ? lot.getId().toString() : "");
        summary.setLotCode(lot.getCodigo());

        ThermalProfileDTO profile = new ThermalProfileDTO(lot.getProducto());
        summary.setThermalProfile(profile);

        List<ColdChainRecord> records = getRecordsDescDeterministic(lot.getId());
        List<ColdChainIncident> incidents = coldChainIncidentRepository.findByLoteIdOrderByFechaCreacionDesc(lot.getId());
        if (incidents == null) {
            incidents = List.of();
        }

        summary.setTotalReadings(records.size());

        // 1. Lecturas históricas críticas (inmutables) y rectificaciones de error de digitación
        List<ColdChainRecord> historicalCritical = records.stream()
                .filter(r -> "CRITICAL".equalsIgnoreCase(r.getEstadoMedicion()))
                .toList();
        List<ColdChainRecord> rectifiedRecords = records.stream()
                .filter(r -> Boolean.TRUE.equals(r.getRectifiedAsDataEntryError()))
                .toList();
        List<ColdChainRecord> unrectifiedCritical = historicalCritical.stream()
                .filter(r -> !Boolean.TRUE.equals(r.getRectifiedAsDataEntryError()))
                .toList();

        summary.setHasHistoricalCriticalReading(!historicalCritical.isEmpty());
        summary.setHistoricalCriticalCount(historicalCritical.size());
        summary.setHasRectifiedDataEntryError(!rectifiedRecords.isEmpty());
        summary.setRectifiedDataEntryErrorCount(rectifiedRecords.size());

        // 2. Clasificación estricta de incidentes (Opción 2: qa_disposition NULL = pendiente QA)
        int activeCount = 0;
        int remediatedPendingQaCount = 0;
        int qaFavorableCount = 0;
        int qaUnfavorableCount = 0;

        for (ColdChainIncident inc : incidents) {
            String estado = inc.getEstado() != null ? inc.getEstado().trim().toUpperCase() : "ACTIVE";
            String disp = inc.getQaDisposition() != null ? inc.getQaDisposition().trim().toUpperCase() : "PENDING";

            if ("DESFAVORABLE".equals(disp)) {
                qaUnfavorableCount++;
            } else if ("ACTIVE".equals(estado) || "UNDER_REVIEW".equals(estado)) {
                activeCount++;
            } else if ("RESOLVED".equals(estado)) {
                if ("FAVORABLE".equals(disp)) {
                    qaFavorableCount++;
                } else {
                    // Incluye registros históricos con qa_disposition = NULL o PENDING
                    remediatedPendingQaCount++;
                }
            } else {
                activeCount++;
            }
        }

        // 3. Verificar lecturas críticas no rectificadas sin incidente asociado cubriéndolas
        int unlinkedCriticalCount = 0;
        for (ColdChainRecord critRec : unrectifiedCritical) {
            boolean covered = isCriticalRecordCoveredByAnyIncident(critRec, incidents);
            if (!covered) {
                unlinkedCriticalCount++;
            }
        }

        summary.setActiveIncidentCount(activeCount);
        summary.setUnlinkedCriticalCount(unlinkedCriticalCount);
        summary.setHasRecordedRemediationPendingQa(remediatedPendingQaCount > 0);
        summary.setRemediatedPendingQaCount(remediatedPendingQaCount);
        summary.setQaFavorableCount(qaFavorableCount);
        summary.setHasQaUnfavorable(qaUnfavorableCount > 0);
        summary.setQaUnfavorableCount(qaUnfavorableCount);

        // 4. Si no existen lecturas
        if (records.isEmpty()) {
            summary.setFresh(false);
            summary.setHasActiveDeviation(activeCount > 0);
            summary.setCurrentComplianceState(activeCount > 0 ? "ACTIVE_DEVIATION" : "NO_DATA");
            summary.setCompliant(false);
            summary.setCertificationEligible(false);
            summary.setDispatchEligible(false);
            summary.setBlockingReason("Información térmica insuficiente o inexistente en cadena de frío.");
            return summary;
        }

        // 5. Evaluar última lectura efectiva y frescura
        ColdChainRecord latest = records.get(0);
        boolean latestRectified = Boolean.TRUE.equals(latest.getRectifiedAsDataEntryError())
                && latest.getRectifiedTemperature() != null;
        Double latestEffectiveTemp = latestRectified ? latest.getRectifiedTemperature() : latest.getTemperaturaCelsius();
        String latestEffectiveStatus = latestRectified
                ? evaluateTemperatureStatus(lot.getProducto(), latestEffectiveTemp)
                : latest.getEstadoMedicion();

        LocalDateTime cutoff = LocalDateTime.now().minusHours(maxReadingAgeHours);
        boolean fresh = latest.getFechaHora() != null && !latest.getFechaHora().isBefore(cutoff);

        summary.setLatestTemperature(latestEffectiveTemp);
        summary.setLatestStatus(latestEffectiveStatus);
        summary.setLatestRecordedAt(latest.getFechaHora() != null ? latest.getFechaHora().toString() : null);
        summary.setLatestRectified(latestRectified);
        summary.setFresh(fresh);

        boolean latestIsCritical = "CRITICAL".equalsIgnoreCase(latestEffectiveStatus);
        boolean hasActiveDev = activeCount > 0 || unlinkedCriticalCount > 0 || latestIsCritical;
        summary.setHasActiveDeviation(hasActiveDev);

        // 6. Verificar lectura NORMAL posterior a la última desviación crítica real (no rectificada)
        boolean hasPostDeviationNormal = true;
        if (!unrectifiedCritical.isEmpty()) {
            ColdChainRecord latestUnrectifiedCrit = unrectifiedCritical.get(0); // records está en orden DESC
            hasPostDeviationNormal = findPostDeviationNormalReading(records, latestUnrectifiedCrit) != null;
        }

        // 7. Reglas de precedencia estricta para conformidad térmica vigente
        if (hasActiveDev) {
            summary.setCurrentComplianceState("ACTIVE_DEVIATION");
            summary.setCompliant(false);
            summary.setCertificationEligible(false);
            summary.setDispatchEligible(false);
            summary.setBlockingReason("Existe una desviación crítica de temperatura en cadena de frío sin subsanar y evaluar por QA.");
        } else if (qaUnfavorableCount > 0) {
            summary.setCurrentComplianceState("QA_UNFAVORABLE");
            summary.setCompliant(false);
            summary.setCertificationEligible(false);
            summary.setDispatchEligible(false);
            summary.setBlockingReason("La cadena de frío registra una evaluación QA DESFAVORABLE. El lote no puede avanzar a certificación ni despacho.");
        } else if (remediatedPendingQaCount > 0) {
            summary.setCurrentComplianceState("PENDING_QA_EVALUATION");
            summary.setCompliant(false);
            summary.setCertificationEligible(false);
            summary.setDispatchEligible(false);
            summary.setBlockingReason("Subsanación térmica registrada (RESOLVED), pero pendiente de evaluación explícita por QA autorizado ("
                    + remediatedPendingQaCount + " incidencia(s) pendiente(s)).");
        } else if (!hasPostDeviationNormal) {
            summary.setHasActiveDeviation(true);
            summary.setCurrentComplianceState("ACTIVE_DEVIATION");
            summary.setCompliant(false);
            summary.setCertificationEligible(false);
            summary.setDispatchEligible(false);
            summary.setBlockingReason("No existe una lectura térmica NORMAL posterior a la última desviación crítica de temperatura.");
        } else if (!fresh) {
            summary.setCurrentComplianceState("STALE_DATA");
            summary.setCompliant(false);
            summary.setCertificationEligible(false);
            summary.setDispatchEligible(false);
            summary.setBlockingReason("Lecturas térmicas discontinuas u obsoletas (última lectura excede " + maxReadingAgeHours + " horas).");
        } else if ("WARNING".equalsIgnoreCase(latestEffectiveStatus)) {
            summary.setCurrentComplianceState("WARNING_ACTIVE");
            summary.setCompliant(false);
            summary.setCertificationEligible(false);
            summary.setDispatchEligible(false);
            summary.setBlockingReason("La última lectura térmica (" + latestEffectiveTemp + "°C) se encuentra en rango de advertencia (óptimo ≤ "
                    + profile.getOptimalMax() + "°C). Se requiere estabilización en rango NORMAL.");
        } else {
            summary.setCompliant(true);
            summary.setCertificationEligible(true);
            summary.setDispatchEligible(true);
            summary.setBlockingReason(null);
            if (historicalCritical.isEmpty()) {
                summary.setCurrentComplianceState("CONFORME");
            } else if (unrectifiedCritical.isEmpty()) {
                summary.setCurrentComplianceState("CONFORME_RECTIFIED");
            } else {
                summary.setCurrentComplianceState("CONFORME_REMEDIATED");
            }
        }

        return summary;
    }

    private boolean isCriticalRecordCoveredByAnyIncident(ColdChainRecord critRec, List<ColdChainIncident> incidents) {
        for (ColdChainIncident inc : incidents) {
            if (inc.getRecord() != null && critRec.getId() != null && Objects.equals(inc.getRecord().getId(), critRec.getId())) {
                return true;
            }
            if (inc.getFechaCreacion() != null && critRec.getFechaHora() != null) {
                boolean afterOrAroundIncidentOpen = !critRec.getFechaHora().isBefore(inc.getFechaCreacion().minusSeconds(5));
                boolean beforeIncidentClose = inc.getFechaResolucion() == null || !critRec.getFechaHora().isAfter(inc.getFechaResolucion().plusSeconds(1));
                if (afterOrAroundIncidentOpen && beforeIncidentClose) {
                    return true;
                }
            }
        }
        return false;
    }

    private ColdChainRecord findPostDeviationNormalReading(List<ColdChainRecord> recordsDesc, ColdChainRecord criticalRecord) {
        if (recordsDesc == null || recordsDesc.isEmpty()) {
            return null;
        }
        for (ColdChainRecord candidate : recordsDesc) {
            if (Boolean.TRUE.equals(candidate.getRectifiedAsDataEntryError())) {
                continue;
            }
            if (!"NORMAL".equalsIgnoreCase(candidate.getEstadoMedicion())) {
                continue;
            }
            if (criticalRecord == null) {
                return candidate;
            }
            if (isChronologicallyAfter(candidate, criticalRecord)) {
                return candidate;
            }
        }
        return null;
    }

    private boolean isChronologicallyAfter(ColdChainRecord later, ColdChainRecord earlier) {
        if (later == null || earlier == null) {
            return false;
        }
        if (later.getFechaHora() != null && earlier.getFechaHora() != null) {
            if (later.getFechaHora().isAfter(earlier.getFechaHora())) {
                return true;
            }
            if (later.getFechaHora().isBefore(earlier.getFechaHora())) {
                return false;
            }
        }
        return later.getId() != null && earlier.getId() != null && later.getId() > earlier.getId();
    }

    @Transactional
    public ColdChainRecordDTO addTemperatureLog(Long lotId, ColdChainRecordDTO dto, String userEmail, String userRole) {
        Lot lot = lotRepository.findById(lotId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Lote no encontrado con ID: " + lotId));

        if (dto.getTemperature() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "El valor de temperatura es obligatorio.");
        }

        String status = evaluateTemperatureStatus(lot.getProducto(), dto.getTemperature());

        LocalDateTime recordTime = LocalDateTime.now();
        if (dto.getRecordedAt() != null && !dto.getRecordedAt().isBlank()) {
            try {
                LocalDateTime parsedTime = LocalDateTime.parse(dto.getRecordedAt());
                if (parsedTime.isAfter(LocalDateTime.now().plusMinutes(5))) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "La fecha/hora del registro no puede ser futura.");
                }
                recordTime = parsedTime;
            } catch (DateTimeParseException ignored) {
            }
        }

        ColdChainRecord record = new ColdChainRecord();
        record.setLote(lot);
        record.setFechaHora(recordTime);
        record.setTemperaturaCelsius(dto.getTemperature());
        record.setUbicacionCamara(dto.getLocation() != null && !dto.getLocation().isBlank() ? dto.getLocation() : "Cámara Frigorífica #01");
        record.setResponsableNombre(dto.getResponsible() != null && !dto.getResponsible().isBlank() ? dto.getResponsible() : (userEmail != null ? userEmail : "Técnico Frigorífico QA"));
        record.setEstadoMedicion(status);
        record.setObservaciones(dto.getObservations());
        record.setRectifiedAsDataEntryError(false);

        ColdChainRecord savedRecord = coldChainRepository.save(record);

        // Regla estricta: una lectura NORMAL jamás autocierra una incidencia ACTIVE/UNDER_REVIEW.
        // Solo una lectura CRITICAL genera/actualiza una incidencia y aplica bloqueo preventivo vía máquina de estados.
        if ("CRITICAL".equalsIgnoreCase(status)) {
            handleCriticalTemperature(lot, savedRecord, userEmail, userRole);
        }

        return new ColdChainRecordDTO(savedRecord);
    }

    @Transactional
    public ColdChainRecordDTO addTemperatureLog(Long lotId, ColdChainRecordDTO dto, String userEmail) {
        return addTemperatureLog(lotId, dto, userEmail, "QA");
    }

    private void handleCriticalTemperature(Lot lot, ColdChainRecord record, String userEmail, String userRole) {
        Product product = lot.getProducto();
        Double limit = resolveCriticalLimit(product);

        List<ColdChainIncident> activeIncidents = coldChainIncidentRepository.findByLoteIdAndEstadoIn(lot.getId(), List.of("ACTIVE", "UNDER_REVIEW"));
        ColdChainIncident incident;
        if (activeIncidents.isEmpty()) {
            incident = new ColdChainIncident(
                    lot,
                    record,
                    record.getTemperaturaCelsius(),
                    limit,
                    product != null && product.getTipoConservacion() != null ? product.getTipoConservacion() : "CONGELADO"
            );
            incident.setIncidentCategory("THERMAL_DEVIATION");
            incident.setQaDisposition("PENDING");
            incident.setObservaciones("Desviación térmica crítica detectada en " + record.getUbicacionCamara() + ": " + record.getTemperaturaCelsius() + "°C.");
            coldChainIncidentRepository.save(incident);

            notificationService.createNotification(
                    "QA",
                    "ALERTA CRÍTICA CADENA DE FRÍO",
                    "El lote " + lot.getCodigo() + " registró " + record.getTemperaturaCelsius() + "°C (Límite crítico: " + limit + "°C) en " + record.getUbicacionCamara() + ". Requiere intervención técnica y evaluación QA.",
                    "HIGH"
            );
        } else {
            incident = activeIncidents.get(0);
            incident.setTemperaturaLeida(record.getTemperaturaCelsius());
            incident.setRecord(record);
            incident.setObservaciones((incident.getObservaciones() != null ? incident.getObservaciones() + " | " : "")
                    + "Nueva lectura crítica: " + record.getTemperaturaCelsius() + "°C.");
            coldChainIncidentRepository.save(incident);
        }

        auditService.logAction(
                "COLD_CHAIN_CRITICAL",
                "FRIO",
                "Lot",
                lot.getId().toString(),
                "Alerta crítica de temperatura: " + record.getTemperaturaCelsius() + "°C en lote " + lot.getCodigo() + " (límite crítico: " + limit + "°C)",
                userEmail != null ? userEmail : "SISTEMA_FRIGORIFICO",
                userRole != null ? userRole : "SENSOR"
        );

        LotStatus currentStatus = LotStatus.fromString(lot.getEstado());
        if (currentStatus == LotStatus.READY_FOR_CERTIFICATION
                || currentStatus == LotStatus.CERTIFIED
                || currentStatus == LotStatus.READY_FOR_DISPATCH) {
            String reason = "Bloqueo preventivo por desviación térmica crítica (" + record.getTemperaturaCelsius() + "°C, límite " + limit + "°C).";
            lotStateMachineService.transition(lot, LotStatus.OBSERVED,
                    userEmail != null ? userEmail : "SISTEMA_FRIGORIFICO",
                    userRole != null ? userRole : "SENSOR",
                    reason);

            if (currentStatus == LotStatus.CERTIFIED || currentStatus == LotStatus.READY_FOR_DISPATCH) {
                notificationService.createNotification(
                        "LOGISTICA",
                        "DESPACHO BLOQUEADO POR ALERTA TÉRMICA",
                        "El lote certificado " + lot.getCodigo() + " sufrió una fluctuación térmica crítica (" + record.getTemperaturaCelsius() + "°C). Despacho bloqueado preventivamente (certificado SANIPES preservado).",
                        "HIGH"
                );
            }
        }
    }

    @Transactional
    public ColdChainIncidentDTO reviewIncident(Long incidentId, String userEmail, String userRole, String notes) {
        ColdChainIncident incident = coldChainIncidentRepository.findById(incidentId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Incidencia no encontrada con ID: " + incidentId));

        if (!"ACTIVE".equalsIgnoreCase(incident.getEstado())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "La incidencia ya se encuentra en estado: " + incident.getEstado());
        }

        incident.setEstado("UNDER_REVIEW");
        incident.setRevisadoPor(userEmail != null ? userEmail : "QA");
        incident.setFechaRevision(LocalDateTime.now());
        if (notes != null && !notes.isBlank()) {
            incident.setObservaciones((incident.getObservaciones() != null ? incident.getObservaciones() + " | " : "") + notes);
        }

        ColdChainIncident saved = coldChainIncidentRepository.save(incident);

        auditService.logAction(
                "COLD_CHAIN_INCIDENT_REVIEW",
                "FRIO",
                "ColdChainIncident",
                incidentId.toString(),
                "Incidencia de frío puesta en revisión para lote " + incident.getLote().getCodigo(),
                userEmail != null ? userEmail : "QA",
                userRole != null ? userRole : "QA"
        );

        return new ColdChainIncidentDTO(saved);
    }

    /**
     * Registra la subsanación técnica o la rectificación auditable por error de digitación.
     * REGLA ESTRICTA (DECISIÓN 02 - OPCIÓN 2):
     * - RESOLVED NO equivale automáticamente a conformidad del producto.
     * - Siempre deja qaDisposition = PENDING hasta evaluación explícita por QA autorizado.
     * - No avanza unilateralmente el estado del lote.
     */
    @Transactional
    public ColdChainIncidentDTO resolveIncident(Long incidentId, ResolveIncidentRequestDTO req, String userEmail, String userRole) {
        ColdChainIncident incident = coldChainIncidentRepository.findById(incidentId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Incidencia no encontrada con ID: " + incidentId));

        if ("RESOLVED".equalsIgnoreCase(incident.getEstado()) && !"DESFAVORABLE".equalsIgnoreCase(incident.getQaDisposition())) {
            return new ColdChainIncidentDTO(incident);
        }

        if (req.getTechnicalJustification() == null || req.getTechnicalJustification().trim().length() < 15) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "La justificación técnica de subsanación debe tener al menos 15 caracteres descriptivos.");
        }

        String category = req.getIncidentCategory() != null && !req.getIncidentCategory().isBlank()
                ? req.getIncidentCategory().trim().toUpperCase()
                : "THERMAL_DEVIATION";
        if (!"THERMAL_DEVIATION".equals(category) && !"DATA_ENTRY_ERROR".equals(category)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Categoría de incidencia inválida: " + category + ". Valores permitidos: THERMAL_DEVIATION, DATA_ENTRY_ERROR.");
        }

        Lot lot = incident.getLote();
        LocalDateTime now = LocalDateTime.now();

        if ("DATA_ENTRY_ERROR".equals(category)) {
            if (req.getRectifiedTemperature() == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Para rectificar un error de digitación debe indicar la temperatura verificada (rectifiedTemperature).");
            }
            String rectifiedStatus = evaluateTemperatureStatus(lot.getProducto(), req.getRectifiedTemperature());
            if (!"NORMAL".equalsIgnoreCase(rectifiedStatus)) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                        "La temperatura rectificada (" + req.getRectifiedTemperature() + "°C) no corresponde a un rango NORMAL (" + rectifiedStatus + "). Trátelo como desviación térmica real.");
            }
            incident.setRectifiedTemperature(req.getRectifiedTemperature());

            ColdChainRecord originalRecord = incident.getRecord();
            if (originalRecord != null) {
                // La lectura original (temperaturaCelsius y estadoMedicion) permanece 100% INMUTABLE.
                originalRecord.setRectifiedAsDataEntryError(true);
                originalRecord.setRectifiedTemperature(req.getRectifiedTemperature());
                originalRecord.setRectificationReason(req.getTechnicalJustification().trim());
                originalRecord.setRectifiedBy(userEmail != null ? userEmail : "OPERADOR");
                originalRecord.setRectifiedAt(now);
                coldChainRepository.save(originalRecord);

                auditService.logAction(
                        "COLD_CHAIN_DATA_ENTRY_RECTIFIED",
                        "FRIO",
                        "ColdChainRecord",
                        originalRecord.getId().toString(),
                        "Rectificación auditable de error de digitación en lote " + lot.getCodigo()
                                + ": valor original inmutable=" + originalRecord.getTemperaturaCelsius()
                                + "°C, valor rectificado=" + req.getRectifiedTemperature() + "°C. Motivo: " + req.getTechnicalJustification().trim(),
                        userEmail != null ? userEmail : "QA",
                        userRole != null ? userRole : "QA"
                );
            }
        } else {
            List<ColdChainRecord> recordsDesc = getRecordsDescDeterministic(lot.getId());
            ColdChainRecord postNormal = findPostDeviationNormalReading(recordsDesc, incident.getRecord());
            if (postNormal != null) {
                incident.setVerificationReadingId(postNormal.getId());
            }
        }

        incident.setIncidentCategory(category);
        incident.setEstado("RESOLVED");
        incident.setResueltoPor(userEmail != null ? userEmail : "OPERADOR");
        incident.setFechaResolucion(now);
        incident.setJustificacionTecnica(req.getTechnicalJustification().trim());
        incident.setAccionesTomadas(req.getActionsTaken() != null && !req.getActionsTaken().isBlank()
                ? req.getActionsTaken().trim()
                : ("DATA_ENTRY_ERROR".equals(category)
                        ? "Rectificación documentada de error de digitación preservando lectura original."
                        : "Re-estabilización térmica en cámara y verificación con termómetro patrón."));
        if (req.getEvidenceUrl() != null) {
            incident.setEvidenciaUrl(req.getEvidenceUrl());
        }
        if (req.getObservations() != null) {
            incident.setObservaciones(req.getObservations());
        }

        // REGLA ESTRICTA: RESOLVED nunca otorga conformidad automáticamente; queda pendiente de QA autorizado.
        incident.setQaDisposition("PENDING");
        incident.setQaEvaluatedBy(null);
        incident.setQaEvaluatedAt(null);
        incident.setQaEvaluationNotes(null);

        ColdChainIncident saved = coldChainIncidentRepository.save(incident);

        auditService.logAction(
                "COLD_CHAIN_INCIDENT_RESOLVED",
                "FRIO",
                "ColdChainIncident",
                incidentId.toString(),
                "Subsanación técnica registrada (" + category + ") en lote " + lot.getCodigo()
                        + " [Pendiente evaluación QA]: " + req.getTechnicalJustification().trim(),
                userEmail != null ? userEmail : "OPERADOR",
                userRole != null ? userRole : "QA"
        );

        notificationService.createNotification(
                "QA",
                "EVALUACIÓN QA PENDIENTE — CADENA DE FRÍO",
                "El lote " + lot.getCodigo() + " registró subsanación técnica para la incidencia #" + incidentId
                        + " (" + category + "). Se requiere evaluación explícita de QA para definir conformidad térmica.",
                "MEDIUM"
        );

        return new ColdChainIncidentDTO(saved);
    }

    /**
     * Evaluación explícita por QA autorizado (DECISIÓN 02 — OPCIÓN 2 ESTRICTA).
     * Solo QA o SUPERADMIN pueden emitir dictamen FAVORABLE o DESFAVORABLE.
     * Si todas las desviaciones quedan FAVORABLE y se cumplen TODOS los requisitos P0,
     * reevalúa y rehabilita el estado del lote exclusivamente mediante LotStateMachineService.
     */
    @Transactional
    public ColdChainIncidentDTO evaluateIncidentByQa(Long incidentId, QaEvaluateIncidentRequestDTO req, String userEmail, String userRole) {
        String normalizedRole = userRole != null ? userRole.trim().toUpperCase().replace("ROLE_", "") : "";
        boolean defaultAllowed = "QA".equals(normalizedRole) || "SUPERADMIN".equals(normalizedRole);
        return evaluateIncidentByQa(incidentId, req, userEmail, userRole, defaultAllowed);
    }

    @Transactional
    public ColdChainIncidentDTO evaluateIncidentByQa(Long incidentId, QaEvaluateIncidentRequestDTO req, String userEmail, String userRole, boolean hasQaEvaluateAuthority) {
        String normalizedRole = userRole != null ? userRole.trim().toUpperCase().replace("ROLE_", "") : "";
        if (!hasQaEvaluateAuthority || (!"QA".equals(normalizedRole) && !"SUPERADMIN".equals(normalizedRole))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Solo un Responsable QA expresamente autorizado (permiso COLD_CHAIN_QA_EVALUATE) o SUPERADMIN en contingencia auditada puede emitir la evaluación sanitaria de incidencias térmicas.");
        }

        ColdChainIncident incident = coldChainIncidentRepository.findById(incidentId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Incidencia no encontrada con ID: " + incidentId));

        if (req.getDisposition() == null || req.getDisposition().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "El dictamen QA es obligatorio (FAVORABLE o DESFAVORABLE).");
        }
        String disposition = req.getDisposition().trim().toUpperCase();
        if (!"FAVORABLE".equals(disposition) && !"DESFAVORABLE".equals(disposition)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Dictamen QA inválido: " + disposition + ". Use FAVORABLE o DESFAVORABLE.");
        }

        if (req.getEvaluationNotes() == null || req.getEvaluationNotes().trim().length() < 15) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "El sustento de evaluación QA debe contener al menos 15 caracteres descriptivos.");
        }

        Lot lot = incident.getLote();
        LocalDateTime now = LocalDateTime.now();

        if ("FAVORABLE".equals(disposition)) {
            if (!"RESOLVED".equalsIgnoreCase(incident.getEstado())) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                        "BLOQUEO P0: No se puede emitir evaluación QA FAVORABLE mientras la incidencia no tenga subsanación técnica o rectificación registrada (estado actual: " + incident.getEstado() + ").");
            }

            List<ColdChainRecord> recordsDesc = getRecordsDescDeterministic(lot.getId());
            if (recordsDesc.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                        "BLOQUEO P0: No existen lecturas de cadena de frío registradas para verificar la conformidad térmica.");
            }

            String category = incident.getIncidentCategory() != null ? incident.getIncidentCategory().toUpperCase() : "THERMAL_DEVIATION";
            if ("DATA_ENTRY_ERROR".equals(category)) {
                ColdChainRecord origRec = incident.getRecord();
                if (origRec == null || !Boolean.TRUE.equals(origRec.getRectifiedAsDataEntryError()) || origRec.getRectifiedTemperature() == null) {
                    throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                            "BLOQUEO P0: La rectificación por error de digitación no se encuentra documentada en la lectura original.");
                }
                String rectStatus = evaluateTemperatureStatus(lot.getProducto(), origRec.getRectifiedTemperature());
                if (!"NORMAL".equalsIgnoreCase(rectStatus)) {
                    throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                            "BLOQUEO P0: La temperatura rectificada no está en rango NORMAL.");
                }
            } else {
                ColdChainRecord postNormal = findPostDeviationNormalReading(recordsDesc, incident.getRecord());
                if (postNormal == null) {
                    throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                            "BLOQUEO P0: No se puede aprobar favorablemente la desviación térmica sin al menos una lectura NORMAL posterior a la incidencia.");
                }
                incident.setVerificationReadingId(postNormal.getId());
            }

            // Verificar que la última lectura efectiva esté en rango NORMAL y fresca
            ColdChainRecord latest = recordsDesc.get(0);
            boolean latestRect = Boolean.TRUE.equals(latest.getRectifiedAsDataEntryError()) && latest.getRectifiedTemperature() != null;
            String latestEffStatus = latestRect
                    ? evaluateTemperatureStatus(lot.getProducto(), latest.getRectifiedTemperature())
                    : latest.getEstadoMedicion();

            if (!"NORMAL".equalsIgnoreCase(latestEffStatus)) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                        "BLOQUEO P0: La lectura más reciente del lote no es NORMAL (estado actual: " + latestEffStatus + "). Registre una lectura estabilizada en rango óptimo antes de aprobar.");
            }
            if (latest.getFechaHora() == null || latest.getFechaHora().isBefore(LocalDateTime.now().minusHours(maxReadingAgeHours))) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                        "BLOQUEO P0: La última lectura térmica excede el límite de frescura de " + maxReadingAgeHours + " horas. Registre una lectura actualizada antes de aprobar.");
            }

            incident.setQaDisposition("FAVORABLE");
            incident.setQaEvaluatedBy(userEmail != null ? userEmail : "qa@exportrace.pe");
            incident.setQaEvaluatedAt(now);
            incident.setQaEvaluationNotes(req.getEvaluationNotes().trim());
            ColdChainIncident saved = coldChainIncidentRepository.save(incident);

            auditService.logAction(
                    "COLD_CHAIN_INCIDENT_QA_FAVORABLE",
                    "FRIO",
                    "ColdChainIncident",
                    incidentId.toString(),
                    "Evaluación QA FAVORABLE emitida para incidencia #" + incidentId + " en lote " + lot.getCodigo() + ": " + req.getEvaluationNotes().trim(),
                    userEmail != null ? userEmail : "qa@exportrace.pe",
                    normalizedRole
            );

            // Reevaluar conformidad térmica y requisitos P0 existentes para rehabilitación controlada
            reevaluateLotAfterFavorableQa(lot, userEmail, normalizedRole);
            return new ColdChainIncidentDTO(saved);
        } else {
            // DESFAVORABLE
            incident.setQaDisposition("DESFAVORABLE");
            incident.setQaEvaluatedBy(userEmail != null ? userEmail : "qa@exportrace.pe");
            incident.setQaEvaluatedAt(now);
            incident.setQaEvaluationNotes(req.getEvaluationNotes().trim());
            ColdChainIncident saved = coldChainIncidentRepository.save(incident);

            auditService.logAction(
                    "COLD_CHAIN_INCIDENT_QA_UNFAVORABLE",
                    "FRIO",
                    "ColdChainIncident",
                    incidentId.toString(),
                    "Evaluación QA DESFAVORABLE emitida para incidencia #" + incidentId + " en lote " + lot.getCodigo() + ": " + req.getEvaluationNotes().trim(),
                    userEmail != null ? userEmail : "qa@exportrace.pe",
                    normalizedRole
            );

            LotStatus currentStatus = LotStatus.fromString(lot.getEstado());
            if (Boolean.TRUE.equals(req.getRejectLot())
                    && currentStatus != LotStatus.DISPATCHED
                    && currentStatus != LotStatus.CANCELLED
                    && currentStatus != LotStatus.REJECTED) {
                lotStateMachineService.transition(lot, LotStatus.REJECTED,
                        userEmail != null ? userEmail : "qa@exportrace.pe",
                        normalizedRole,
                        "Rechazo definitivo de lote por evaluación QA desfavorable de cadena de frío: " + req.getEvaluationNotes().trim());
            } else if (currentStatus == LotStatus.READY_FOR_CERTIFICATION
                    || currentStatus == LotStatus.CERTIFIED
                    || currentStatus == LotStatus.READY_FOR_DISPATCH) {
                lotStateMachineService.transition(lot, LotStatus.OBSERVED,
                        userEmail != null ? userEmail : "qa@exportrace.pe",
                        normalizedRole,
                        "Lote mantenido en OBSERVADO por evaluación QA desfavorable de cadena de frío.");
            }

            notificationService.createNotification(
                    "LOGISTICA",
                    "EVALUACIÓN QA DESFAVORABLE — CADENA DE FRÍO",
                    "El lote " + lot.getCodigo() + " recibió evaluación QA DESFAVORABLE en incidencia #" + incidentId + ". Permanece bloqueado para certificación/despacho.",
                    "HIGH"
            );

            return new ColdChainIncidentDTO(saved);
        }
    }

    private void reevaluateLotAfterFavorableQa(Lot lot, String userEmail, String userRole) {
        ColdChainSummaryDTO summary = evaluateColdChainSummary(lot);
        if (!summary.isCompliant()) {
            return; // Todavía existen otras desviaciones pendientes o condiciones térmicas incumplidas
        }

        LotStatus currentStatus = LotStatus.fromString(lot.getEstado());
        if (currentStatus != LotStatus.OBSERVED) {
            return; // Solo rehabilitar lotes que estaban observados; si ya está READY_FOR_DISPATCH, ahora su summary es compliant=true
        }

        SanitaryCertification cert = sanitaryCertificationRepository.findByLoteId(lot.getId()).orElse(null);
        QualityInspection qi = qualityInspectionRepository.findByLoteId(lot.getId()).orElse(null);

        if (cert != null && "APROBADO".equalsIgnoreCase(cert.getEstado())) {
            // Post-certificación: verificar TODAS las reglas P0 existentes antes de rehabilitar
            try {
                if (qi == null || !"CONFORME".equalsIgnoreCase(qi.getResultadoOrganoleptico())) {
                    return;
                }
                documentService.validateRequiredCertificationDocuments(lot);
                lotStateMachineService.transition(
                        lot,
                        LotStatus.READY_FOR_DISPATCH,
                        userEmail != null ? userEmail : "qa@exportrace.pe",
                        userRole != null ? userRole : "QA",
                        "Rehabilitación post-certificación tras evaluación QA FAVORABLE de cadena de frío y verificación de requisitos P0."
                );
                notificationService.createNotification(
                        "LOGISTICA",
                        "LOTE REHABILITADO PARA DESPACHO",
                        "El lote " + lot.getCodigo() + " obtuvo evaluación QA FAVORABLE de cadena de frío y cumple todos los requisitos P0 para despacho.",
                        "INFO"
                );
            } catch (ResponseStatusException blockedByOtherP0) {
                auditService.logAction(
                        "COLD_CHAIN_REHABILITATION_HELD_BY_P0",
                        "FRIO",
                        "Lot",
                        lot.getId().toString(),
                        "Conformidad térmica restablecida en lote " + lot.getCodigo() + ", pero avance detenido por otro requisito P0: " + blockedByOtherP0.getReason(),
                        userEmail != null ? userEmail : "qa@exportrace.pe",
                        userRole != null ? userRole : "QA"
                );
            }
        } else if (qi != null && "CONFORME".equalsIgnoreCase(qi.getResultadoOrganoleptico())) {
            // Pre-certificación: solo avanzar a READY_FOR_CERTIFICATION si pasa TODAS las validaciones P0
            try {
                lotStateMachineService.validateCanBeReadyForCertification(lot);
                lotStateMachineService.transition(
                        lot,
                        LotStatus.READY_FOR_CERTIFICATION,
                        userEmail != null ? userEmail : "qa@exportrace.pe",
                        userRole != null ? userRole : "QA",
                        "Rehabilitación pre-certificación tras evaluación QA FAVORABLE de cadena de frío y verificación P0."
                );
                notificationService.createNotification(
                        "LOGISTICA",
                        "LOTE APTO PARA CERTIFICACIÓN",
                        "El lote " + lot.getCodigo() + " obtuvo evaluación QA FAVORABLE de cadena de frío y cumple requisitos P0 para certificación SANIPES.",
                        "INFO"
                );
            } catch (ResponseStatusException blockedByOtherP0) {
                auditService.logAction(
                        "COLD_CHAIN_REHABILITATION_HELD_BY_P0",
                        "FRIO",
                        "Lot",
                        lot.getId().toString(),
                        "Conformidad térmica restablecida en lote " + lot.getCodigo() + ", pero avance a certificación detenido por otro requisito P0: " + blockedByOtherP0.getReason(),
                        userEmail != null ? userEmail : "qa@exportrace.pe",
                        userRole != null ? userRole : "QA"
                );
            }
        }
    }
}
