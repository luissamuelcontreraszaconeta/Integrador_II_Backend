package com.exportrace.service;

import com.exportrace.dto.*;
import com.exportrace.entity.*;
import com.exportrace.repository.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;

@Service
public class LotService {

    private static final Logger log = LoggerFactory.getLogger(LotService.class);

    @Autowired
    private LotRepository lotRepository;

    @Autowired
    private ProductRepository productRepository;

    @Autowired
    private QualityInspectionRepository qualityRepository;

    @Autowired
    private ColdChainRecordRepository coldChainRepository;

    @Autowired
    private ColdChainService coldChainService;

    @Autowired
    private DocumentRepository documentRepository;

    @Autowired
    private DocumentService documentService;

    @Autowired
    private SanitaryCertificationRepository certificationRepository;

    @Autowired
    private DispatchRepository dispatchRepository;

    @Autowired
    private LotHistoryRepository lotHistoryRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private LotStateMachineService stateMachineService;

    @Autowired
    private AuditService auditService;

    public List<LotDTO> getAllLots() {
        return lotRepository.findAllByOrderByFechaCreacionDesc().stream()
                .map(this::toFullDTO)
                .toList();
    }

    public LotDTO getLotById(Long id) {
        Lot lot = lotRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Lote no encontrado con ID: " + id));
        return toFullDTO(lot);
    }

    public LotDTO getLotByCode(String code) {
        Lot lot = lotRepository.findByCodigo(code)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Lote no encontrado con código: " + code));
        return toFullDTO(lot);
    }

    public LotDTO getLotByQrToken(String qrToken) {
        Lot lot = lotRepository.findByQrToken(qrToken)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Lote no encontrado con QR token: " + qrToken));
        return toFullDTO(lot);
    }

    public PublicTraceabilityDTO getPublicTraceability(String qrToken) {
        String cleanToken = qrToken != null ? qrToken.trim() : "";
        if (cleanToken.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Código de trazabilidad inválido.");
        }

        Lot lot = lotRepository.findByQrToken(cleanToken).orElseGet(() -> {
            // Compatibilidad controlada por si se escanea un QR impreso con el token legado de EXP-2026-001
            if ("EXP2026001HASH98412089421".equalsIgnoreCase(cleanToken)) {
                return lotRepository.findByCodigo("EXP-2026-001").orElse(null);
            }
            return null;
        });

        if (lot == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Código de trazabilidad no encontrado: " + cleanToken);
        }

        List<QualityInspection> inspections = qualityRepository.findByLoteIdOrderByNumeroInspeccionAsc(lot.getId());
        QualityInspection qa = inspections.isEmpty() ? null : inspections.get(inspections.size() - 1);
        SanitaryCertification cert = certificationRepository.findByLoteId(lot.getId()).orElse(null);
        Dispatch dispatch = dispatchRepository.findByLoteId(lot.getId()).orElse(null);
        List<ColdChainRecord> coldRecords = coldChainRepository.findByLoteIdOrderByFechaHoraDesc(lot.getId());
        ColdChainSummaryDTO coldSummary = coldChainService.evaluateColdChainSummary(lot);
        List<Document> lotDocs = documentRepository.findByLoteId(lot.getId());
        int operationalP0DocCount = documentService.hasCompleteActiveP0DocumentMetadata(lotDocs) ? 2 : 0;

        return new PublicTraceabilityDTO(lot, qa, cert, dispatch, coldRecords, coldSummary, operationalP0DocCount);
    }

    @Transactional
    public LotDTO createLot(CreateLotRequest req, String userEmail) {
        // CASO 2: Validar peso y campos obligatorios sin fallbacks silenciosos
        if (req.getPesoNetoKg() == null || req.getPesoNetoKg() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "El peso neto es obligatorio y debe ser mayor que cero.");
        }
        if (req.getCantidadEmpaques() == null || req.getCantidadEmpaques() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "La cantidad de empaques es obligatoria y debe ser mayor que cero.");
        }
        if (req.getPlantaProcesamiento() == null || req.getPlantaProcesamiento().trim().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "La planta de procesamiento es obligatoria.");
        }
        if (req.getTipoEmpaque() == null || req.getTipoEmpaque().trim().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "El tipo de empaque es obligatorio.");
        }
        if (req.getProducto() == null || req.getProducto().trim().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "El producto es obligatorio.");
        }

        // CASO 1: Validación y defensa en profundidad contra códigos duplicados
        String code = req.getCodigo();
        if (code != null && !code.trim().isEmpty()) {
            code = code.trim().toUpperCase();
            if (lotRepository.existsByCodigo(code)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Ya existe un lote registrado con el código " + code + ".");
            }
        } else {
            // Auto-generación con protección activa de colisión
            long count = lotRepository.count() + 1;
            do {
                code = String.format("EXP-2026-%03d", count++);
            } while (lotRepository.existsByCodigo(code));
        }

        Product product = null;
        if (req.getProducto() != null && !req.getProducto().trim().isEmpty()) {
            product = productRepository.findByCodigo(req.getProducto()).orElse(null);
            if (product == null) {
                product = productRepository.findByNombre(req.getProducto()).orElse(null);
            }
        }
        if (product == null) {
            product = productRepository.findAll().stream().findFirst().orElse(null);
        }
        if (product == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "El producto especificado no existe en el catálogo.");
        }

        Lot lot = new Lot();
        lot.setCodigo(code);
        lot.setEstado(LotStatus.REGISTERED.name());
        lot.setProducto(product);
        lot.setCantidadEmpaques(req.getCantidadEmpaques());
        lot.setTipoEmpaque(req.getTipoEmpaque());
        lot.setPesoNetoKg(req.getPesoNetoKg());
        lot.setPlantaProcesamiento(req.getPlantaProcesamiento());
        lot.setLineaProcesamiento(req.getLineaProcesamiento() != null && !req.getLineaProcesamiento().trim().isEmpty() 
                ? req.getLineaProcesamiento() : "Línea Principal");
        lot.setProveedor(req.getProveedor() != null && !req.getProveedor().trim().isEmpty() 
                ? req.getProveedor() : "Asociación Pesquera Artesanal");
        lot.setEmbarcacion(req.getEmbarcacion() != null && !req.getEmbarcacion().trim().isEmpty() 
                ? req.getEmbarcacion() : "E/P Don Luis II");
        
        if (req.getFechaProduccion() != null && !req.getFechaProduccion().isEmpty()) {
            try {
                lot.setFechaProduccion(LocalDate.parse(req.getFechaProduccion()));
            } catch (Exception e) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Formato de fecha de producción inválido. Use YYYY-MM-DD.");
            }
        } else {
            lot.setFechaProduccion(LocalDate.now());
        }

        if (req.getFechaVencimiento() != null && !req.getFechaVencimiento().isEmpty()) {
            try {
                lot.setFechaVencimiento(LocalDate.parse(req.getFechaVencimiento()));
            } catch (Exception e) {
                lot.setFechaVencimiento(lot.getFechaProduccion().plusYears(2));
            }
        } else {
            lot.setFechaVencimiento(lot.getFechaProduccion().plusYears(2));
        }

        lot.setInspeccionadoPor(req.getInspeccionadoPor() != null ? req.getInspeccionadoPor() : "Operaciones Planta");
        lot.setObservaciones(req.getObservaciones());

        // Generar token opaco UUID v4 criptográficamente aleatorio (sin exponer código ni ID interno)
        String qrToken = generateSecureQrToken();
        lot.setQrToken(qrToken);

        Lot savedLot;
        try {
            savedLot = lotRepository.save(lot);
        } catch (DataIntegrityViolationException dive) {
            log.warn("[LotService] Unique constraint violation on code '{}'", code);
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Ya existe un lote registrado con el código " + code + ".");
        }

        // Record history entry
        String userName = userEmail != null ? userEmail : "produccion@exportrace.pe";
        String userRole = "PRODUCCION";
        User user = userRepository.findByEmail(userEmail).orElse(null);
        if (user != null) {
            userName = user.getNombre();
            userRole = user.getRole() != null ? user.getRole().getNombre() : "PRODUCCION";
        }

        LotHistory history = new LotHistory(savedLot, null, LotStatus.REGISTERED.name(), userName, userRole, "Creación inicial del lote en sistema");
        lotHistoryRepository.save(history);

        // BR-UAT-02 & BR-UAT-03: No generar lecturas térmicas ni documentos ficticios al crear el lote.
        // Las lecturas de cadena de frío y los documentos PDF obligatorios deben registrarse explícitamente.

        auditService.logAction(
                user != null ? user.getId() : null,
                userEmail != null ? userEmail : "produccion@exportrace.pe",
                userRole,
                "LOT_CREATED",
                "LOTES",
                "Lot",
                String.valueOf(savedLot.getId()),
                "Registro de lote en sistema: " + savedLot.getCodigo() + " (" + savedLot.getPesoNetoKg() + " kg)",
                null,
                "estado: " + savedLot.getEstado() + ", version: " + savedLot.getVersion(),
                "EXITOSO",
                null
        );

        return toFullDTO(savedLot);
    }

    @Transactional
    public LotDTO updateLot(Long id, UpdateLotRequest req, String userEmail) {
        Lot lot = lotRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Lote no encontrado con ID: " + id));

        // CASO 3: Control de Concurrencia Optimista
        if (req.getVersion() != null && lot.getVersion() != null && !req.getVersion().equals(lot.getVersion())) {
            log.warn("[LotService] Optimistic lock conflict on Lot {}: sent version {}, actual version {}",
                    lot.getCodigo(), req.getVersion(), lot.getVersion());

            auditService.logAction(
                    null,
                    userEmail != null ? userEmail : "usuario@exportrace.pe",
                    "USUARIO",
                    "LOT_UPDATE_CONFLICT",
                    "LOTES",
                    "Lot",
                    String.valueOf(id),
                    "Conflicto de concurrencia al actualizar Lote " + lot.getCodigo() + ". Versión recibida: " + req.getVersion() + ", Versión actual: " + lot.getVersion(),
                    "version: " + lot.getVersion(),
                    "version: " + req.getVersion(),
                    "REJECTED",
                    null
            );

            throw new ResponseStatusException(HttpStatus.CONFLICT, "El lote fue modificado por otro usuario. Actualice la información antes de volver a guardar.");
        }

        // Caso 16 / BR-UAT-01: No se puede editar lote certificado, despachado, anulado ni rechazado
        LotStatus currentStatus = LotStatus.fromString(lot.getEstado());
        if (currentStatus == LotStatus.CERTIFIED
                || currentStatus == LotStatus.READY_FOR_DISPATCH
                || currentStatus == LotStatus.DISPATCHED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "BLOQUEO P0: No se pueden modificar los datos de producción de un lote que ya ha sido certificado o despachado (" + currentStatus.getEtiqueta() + ").");
        }
        if (currentStatus == LotStatus.CANCELLED || currentStatus == LotStatus.REJECTED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "BLOQUEO P0: No se pueden modificar los datos de producción de un lote en estado " + currentStatus.getEtiqueta() + ".");
        }

        if (req.getPesoNetoKg() != null) {
            if (req.getPesoNetoKg() <= 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "El peso neto debe ser mayor que cero.");
            }
            lot.setPesoNetoKg(req.getPesoNetoKg());
        }
        if (req.getCantidadEmpaques() != null) {
            if (req.getCantidadEmpaques() <= 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "La cantidad de empaques debe ser mayor que cero.");
            }
            lot.setCantidadEmpaques(req.getCantidadEmpaques());
        }
        if (req.getTipoEmpaque() != null && !req.getTipoEmpaque().trim().isEmpty()) {
            lot.setTipoEmpaque(req.getTipoEmpaque());
        }
        if (req.getPlantaProcesamiento() != null && !req.getPlantaProcesamiento().trim().isEmpty()) {
            lot.setPlantaProcesamiento(req.getPlantaProcesamiento());
        }
        if (req.getLineaProcesamiento() != null) {
            lot.setLineaProcesamiento(req.getLineaProcesamiento());
        }
        if (req.getProveedor() != null) {
            lot.setProveedor(req.getProveedor());
        }
        if (req.getEmbarcacion() != null) {
            lot.setEmbarcacion(req.getEmbarcacion());
        }
        if (req.getObservaciones() != null) {
            lot.setObservaciones(req.getObservaciones());
        }
        if (req.getInspeccionadoPor() != null) {
            lot.setInspeccionadoPor(req.getInspeccionadoPor());
        }
        if (req.getFechaProduccion() != null && !req.getFechaProduccion().trim().isEmpty()) {
            try {
                lot.setFechaProduccion(LocalDate.parse(req.getFechaProduccion().trim()));
            } catch (Exception e) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Formato de fecha de producción inválido (esperado YYYY-MM-DD).");
            }
        }
        lot.setFechaActualizacion(LocalDateTime.now());

        Lot saved;
        try {
            saved = lotRepository.saveAndFlush(lot);
        } catch (org.springframework.orm.ObjectOptimisticLockingFailureException oolfe) {
            auditService.logAction(
                    null,
                    userEmail != null ? userEmail : "usuario@exportrace.pe",
                    "USUARIO",
                    "LOT_UPDATE_CONFLICT",
                    "LOTES",
                    "Lot",
                    String.valueOf(id),
                    "Conflicto de concurrencia capturado en persistencia para Lote " + lot.getCodigo(),
                    null,
                    null,
                    "REJECTED",
                    null
            );
            throw new ResponseStatusException(HttpStatus.CONFLICT, "El lote fue modificado por otro usuario. Actualice la información antes de volver a guardar.");
        }

        User user = userRepository.findByEmail(userEmail).orElse(null);
        auditService.logAction(
                user != null ? user.getId() : null,
                userEmail != null ? userEmail : "usuario@exportrace.pe",
                user != null && user.getRole() != null ? user.getRole().getNombre() : "PRODUCCION",
                "LOT_UPDATED",
                "LOTES",
                "Lot",
                String.valueOf(saved.getId()),
                "Lote actualizado: " + saved.getCodigo() + " (Peso: " + saved.getPesoNetoKg() + " kg)",
                null,
                "version: " + saved.getVersion(),
                "EXITOSO",
                null
        );

        return toFullDTO(saved);
    }

    @Transactional
    public LotDTO cancelLot(Long id, CancelLotRequest req, String userEmail) {
        Lot lot = lotRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Lote no encontrado con ID: " + id));

        String reason = req != null && req.getReason() != null ? req.getReason().trim() : "";
        if (reason.length() < 15) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "El motivo de anulación es obligatorio y debe contener al menos 15 caracteres.");
        }

        if (req.getVersion() != null && lot.getVersion() != null && !req.getVersion().equals(lot.getVersion())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "El lote fue modificado por otro usuario. Actualice la información antes de anular.");
        }

        User user = userEmail != null ? userRepository.findByEmail(userEmail).orElse(null) : null;
        String userName = user != null && user.getNombre() != null ? user.getNombre() : (userEmail != null ? userEmail : "sistema@exportrace.pe");
        String userRole = user != null && user.getRole() != null && user.getRole().getNombre() != null
                ? user.getRole().getNombre().toUpperCase()
                : "PRODUCCION";

        if ("QA".equals(userRole) || "LOGISTICA".equals(userRole) || "GERENCIA".equals(userRole)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Acceso denegado: el rol " + userRole + " no está autorizado para anular lotes.");
        }

        LotStatus currentStatus = LotStatus.fromString(lot.getEstado());
        if (currentStatus == LotStatus.CANCELLED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "El lote " + lot.getCodigo() + " ya se encuentra ANULADO.");
        }
        if (currentStatus == LotStatus.REJECTED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "BLOQUEO P0: No se puede anular el lote " + lot.getCodigo() + " porque se encuentra RECHAZADO (estado terminal definitivo).");
        }
        if (currentStatus == LotStatus.IN_CERTIFICATION
                || currentStatus == LotStatus.CERTIFIED
                || currentStatus == LotStatus.READY_FOR_DISPATCH
                || currentStatus == LotStatus.DISPATCHED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "BLOQUEO P0: No se puede anular un lote en proceso avanzado de certificación o despacho (" + currentStatus.getEtiqueta() + ").");
        }
        if (certificationRepository.findByLoteId(lot.getId()).isPresent()
                || dispatchRepository.findByLoteId(lot.getId()).isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "BLOQUEO P0: No se puede anular el lote " + lot.getCodigo() + " porque ya posee trámite de certificación SANIPES o despacho registrado.");
        }
        if ("PRODUCCION".equals(userRole) && currentStatus != LotStatus.REGISTERED) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "El rol PRODUCCION solo puede anular lotes en estado Registrado. Para lotes en estado "
                            + currentStatus.getEtiqueta() + " solicite anulación a ADMINISTRADOR.");
        }

        String previousStatus = lot.getEstado();
        Lot cancelledLot = stateMachineService.transition(lot, LotStatus.CANCELLED, userName, userRole, "Anulación lógica: " + reason);

        auditService.logAction(
                user != null ? user.getId() : null,
                userEmail != null ? userEmail : "sistema@exportrace.pe",
                userRole,
                "LOT_CANCELLED",
                "LOTES",
                "Lot",
                String.valueOf(cancelledLot.getId()),
                "Lote " + cancelledLot.getCodigo() + " anulado lógicamente. Motivo: " + reason,
                "estado: " + previousStatus,
                "estado: CANCELLED",
                "EXITOSO",
                null
        );

        return toFullDTO(cancelledLot);
    }

    @Transactional
    public LotDTO updateLotStatus(Long id, LotStatusUpdateRequest req, String userEmail) {
        Lot lot = lotRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Lote no encontrado con ID: " + id));

        LotStatus targetStatus = LotStatus.fromString(req.getStatus());
        String userName = req.getUserName() != null ? req.getUserName() : userEmail;
        String userRole = req.getUserRole() != null ? req.getUserRole() : "USUARIO";

        Lot updatedLot = stateMachineService.transition(lot, targetStatus, userName, userRole, req.getComment());
        return toFullDTO(updatedLot);
    }

    public LotDTO toFullDTO(Lot lot) {
        LotDTO dto = new LotDTO(lot);

        // Map Quality Inspections history (1:N) & latest inspection
        List<QualityInspection> inspections = qualityRepository.findByLoteIdOrderByNumeroInspeccionAsc(lot.getId());
        if (!inspections.isEmpty()) {
            dto.setQaInspections(inspections.stream().map(QAInspectionDTO::new).toList());
            dto.setQa(new QAInspectionDTO(inspections.get(inspections.size() - 1)));
        }

        // Map Cold Chain logs, incidents, thermal profile & authoritative compliance summary (OBS-RC4-02)
        List<ColdChainRecord> ccrList = coldChainRepository.findByLoteIdOrderByFechaHoraDesc(lot.getId());
        dto.setColdChainLogs(ccrList.stream().map(ColdChainRecordDTO::new).toList());
        dto.setColdChainIncidents(coldChainService.getIncidentsByLotId(lot.getId()));
        ColdChainSummaryDTO coldSummary = coldChainService.evaluateColdChainSummary(lot);
        dto.setColdChainSummary(coldSummary);
        dto.setThermalProfile(coldSummary.getThermalProfile());

        // Map Documents
        List<Document> docList = documentRepository.findByLoteId(lot.getId());
        dto.setDocuments(docList.stream().map(LotDocumentDTO::new).toList());

        // Map Sanitary Certification if present
        SanitaryCertification cert = certificationRepository.findByLoteId(lot.getId()).orElse(null);
        if (cert != null) {
            dto.setCertificationId(String.valueOf(lot.getId()));
        }

        // Map Dispatch Info if present
        Dispatch disp = dispatchRepository.findByLoteId(lot.getId()).orElse(null);
        if (disp != null) {
            java.util.Map<String, Object> dispMap = new java.util.LinkedHashMap<>();
            dispMap.put("authorizedAt", disp.getFechaDespacho() != null ? disp.getFechaDespacho().toString() : dto.getUpdatedAt());
            dispMap.put("authorizedBy", "Logística ExporTrace");
            dispMap.put("destinationPort", disp.getPuertoDestino() != null ? disp.getPuertoDestino() : "Puerto Internacional");
            dispMap.put("destinationCountry", disp.getPuertoDestino() != null && disp.getPuertoDestino().contains(",")
                    ? disp.getPuertoDestino().substring(disp.getPuertoDestino().lastIndexOf(",") + 1).trim()
                    : "Destino Exportación");
            dispMap.put("containerNumber", disp.getNumeroContenedor() != null ? disp.getNumeroContenedor() : "");
            dispMap.put("sealNumber", disp.getPrecintoSeguridad() != null ? disp.getPrecintoSeguridad() : "");
            dispMap.put("shippingLine", disp.getTransportista() != null ? disp.getTransportista() : "");
            dispMap.put("estimatedDeparture", disp.getFechaEstimadaLlegada() != null
                    ? disp.getFechaEstimadaLlegada().toLocalDate().toString()
                    : LocalDate.now().plusDays(15).toString());
            dto.setDispatchInfo(dispMap);
        }

        // Compute Validation & Timeline from current relational state (single source of truth: coldSummary & active P0 docs)
        boolean hasProd = dto.getProduction() != null && dto.getProduction().getQuantity() != null && dto.getProduction().getQuantity() > 0;
        boolean hasQaConforme = dto.getQa() != null && "CONFORME".equalsIgnoreCase(dto.getQa().getOrganolepticResult());
        boolean hasColdOk = coldSummary.isCompliant();
        boolean hasDocs = documentService.hasCompleteActiveP0DocumentMetadata(docList);
        boolean isAllPass = hasProd && hasQaConforme && hasColdOk && hasDocs;

        Double optMax = coldSummary.getThermalProfile() != null && coldSummary.getThermalProfile().getOptimalMax() != null
                ? coldSummary.getThermalProfile().getOptimalMax()
                : -18.0;
        String coldValidationLabel = String.format(java.util.Locale.US, "Cadena de frío conforme (óptimo ≤ %.1f°C)", optMax);

        java.util.List<java.util.Map<String, Object>> valItems = java.util.List.of(
                java.util.Map.of("key", "prod", "label", "Información de producción completa", "status", hasProd ? "PASS" : "FAIL"),
                java.util.Map.of("key", "qa", "label", "Control de calidad QA registrado y conforme", "status", hasQaConforme ? "PASS" : (dto.getQa() != null ? "FAIL" : "PENDING")),
                java.util.Map.of("key", "cold", "label", coldValidationLabel, "status", hasColdOk ? "PASS" : (ccrList.isEmpty() ? "PENDING" : "FAIL")),
                java.util.Map.of("key", "docs", "label", "Documentación obligatoria adjunta (Declaración Jurada, Pesaje)", "status", hasDocs ? "PASS" : "PENDING")
        );
        java.util.List<String> valObservations = new java.util.ArrayList<>();
        if (!hasColdOk && coldSummary.getBlockingReason() != null) {
            valObservations.add(coldSummary.getBlockingReason());
        }
        java.util.Map<String, Object> validationMap = new java.util.LinkedHashMap<>();
        validationMap.put("isValidated", isAllPass);
        validationMap.put("validatedAt", dto.getUpdatedAt());
        validationMap.put("validatedBy", "Motor ExporTrace P0");
        validationMap.put("items", valItems);
        validationMap.put("observations", valObservations);
        dto.setValidation(validationMap);

        String st = lot.getEstado() != null ? lot.getEstado() : "REGISTERED";
        String qaStageStatus = hasQaConforme ? "COMPLETED" : (dto.getQa() != null ? "OBSERVED" : ("REGISTERED".equals(st) || "UNDER_QA_INSPECTION".equals(st) ? "IN_PROGRESS" : "PENDING"));
        String coldStageStatus = ccrList.isEmpty() ? "PENDING" : (hasColdOk ? "COMPLETED" : "OBSERVED");
        String valStageStatus = isAllPass ? "COMPLETED" : ("OBSERVED".equals(st) ? "OBSERVED" : "PENDING");
        String certStageStatus = ("CERTIFIED".equals(st) || "READY_FOR_DISPATCH".equals(st) || "DISPATCHED".equals(st))
                ? "COMPLETED"
                : ("IN_CERTIFICATION".equals(st) ? "IN_PROGRESS" : "PENDING");
        String dispStageStatus = "DISPATCHED".equals(st)
                ? "COMPLETED"
                : ("READY_FOR_DISPATCH".equals(st) ? "IN_PROGRESS" : "PENDING");

        dto.setTimeline(java.util.List.of(
                java.util.Map.of("stage", "PRODUCCION", "status", "COMPLETED", "updatedAt", dto.getCreatedAt()),
                java.util.Map.of("stage", "QA", "status", qaStageStatus, "updatedAt", dto.getQa() != null && dto.getQa().getInspectedAt() != null ? dto.getQa().getInspectedAt() : dto.getUpdatedAt()),
                java.util.Map.of("stage", "COLD_CHAIN", "status", coldStageStatus, "updatedAt", !ccrList.isEmpty() && ccrList.get(0).getFechaHora() != null ? ccrList.get(0).getFechaHora().toString() : ""),
                java.util.Map.of("stage", "VALIDACION", "status", valStageStatus, "updatedAt", isAllPass ? dto.getUpdatedAt() : ""),
                java.util.Map.of("stage", "CERTIFICACION", "status", certStageStatus, "updatedAt", cert != null && cert.getFechaSolicitud() != null ? cert.getFechaSolicitud().toString() : ""),
                java.util.Map.of("stage", "DESPACHO", "status", dispStageStatus, "updatedAt", disp != null && disp.getFechaDespacho() != null ? disp.getFechaDespacho().toString() : "")
        ));

        return dto;
    }

    private String generateSecureQrToken() {
        String token;
        do {
            token = java.util.UUID.randomUUID().toString();
        } while (lotRepository.findByQrToken(token).isPresent());
        return token;
    }
}
