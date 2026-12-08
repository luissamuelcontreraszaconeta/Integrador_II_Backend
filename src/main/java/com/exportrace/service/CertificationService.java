package com.exportrace.service;

import com.exportrace.entity.Lot;
import com.exportrace.entity.LotStatus;
import com.exportrace.entity.SanitaryCertification;
import com.exportrace.repository.LotRepository;
import com.exportrace.repository.SanitaryCertificationRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;

@Service
public class CertificationService {

    @Autowired
    private SanitaryCertificationRepository certificationRepository;

    @Autowired
    private LotRepository lotRepository;

    @Autowired
    private LotStateMachineService stateMachineService;

    @Autowired
    private LotConcurrencyLockRegistry lotConcurrencyLockRegistry;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private TransactionTemplate txTemplate() {
        return new TransactionTemplate(transactionManager);
    }

    public List<SanitaryCertification> getAllCertifications() {
        return certificationRepository.findAll();
    }

    public SanitaryCertification getCertificationByLotId(Long lotId) {
        return certificationRepository.findByLoteId(lotId).orElse(null);
    }

    public SanitaryCertification requestCertification(Long lotId, String userEmail) {
        return lotConcurrencyLockRegistry.executeWithLotLock(lotId, () ->
                txTemplate().execute(status -> requestCertificationInternal(lotId, userEmail))
        );
    }

    private SanitaryCertification requestCertificationInternal(Long lotId, String userEmail) {
        Lot lot = lotRepository.findById(lotId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Lote no encontrado con ID: " + lotId));

        // P0 GATEWAY CHECK: Validate QA status, Cold Chain & active P0 Documents before initiating SANIPES request
        stateMachineService.validateCanStartCertification(lot);

        SanitaryCertification cert = certificationRepository.findByLoteId(lotId)
                .orElse(new SanitaryCertification());

        cert.setLote(lot);
        cert.setEstado("SOLICITADO");
        cert.setEntidadEmisora("SANIPES");
        cert.setFechaSolicitud(LocalDateTime.now());
        if (cert.getNumeroCertificado() == null || cert.getNumeroCertificado().isEmpty()) {
            cert.setNumeroCertificado("SANIPES-2026-" + String.format("%05d", (int)(Math.random() * 90000 + 10000)));
        }

        SanitaryCertification saved = certificationRepository.save(cert);

        stateMachineService.transition(lot, LotStatus.IN_CERTIFICATION, userEmail, "LOGISTICA",
                "Solicitud de Certificación Sanitaria tramitada ante SANIPES. Expediente: " + cert.getNumeroCertificado());

        return saved;
    }

    public SanitaryCertification approveCertification(Long lotId, String certNumber, String userEmail) {
        return lotConcurrencyLockRegistry.executeWithLotLock(lotId, () ->
                txTemplate().execute(status -> approveCertificationInternal(lotId, certNumber, userEmail))
        );
    }

    private SanitaryCertification approveCertificationInternal(Long lotId, String certNumber, String userEmail) {
        Lot lot = lotRepository.findById(lotId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Lote no encontrado con ID: " + lotId));

        SanitaryCertification cert = certificationRepository.findByLoteId(lotId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "No existe trámite de certificación iniciado para este lote"));

        // Bloquear aprobación si la solicitud fue suspendida/observada (ej. por anulación de documento P0) o el lote no está EN CERTIFICACIÓN
        if (!"SOLICITADO".equalsIgnoreCase(cert.getEstado())) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "BLOQUEO P0: El trámite de certificación se encuentra en estado '" + cert.getEstado()
                            + "' y no puede aprobarse. Regularice las observaciones y reinicie la solicitud SANIPES.");
        }
        LotStatus currentStatus = LotStatus.fromString(lot.getEstado());
        if (currentStatus != LotStatus.IN_CERTIFICATION) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "BLOQUEO P0: El lote " + lot.getCodigo() + " está en estado " + currentStatus.getEtiqueta()
                            + " (se requiere estado EN CERTIFICACIÓN). Regularice los requisitos y reinicie el trámite SANIPES antes de aprobar.");
        }

        // P0 GATEWAY CHECK completo (QA CONFORME + Cadena de Frío vigente/conforme + Documentos P0 activos e íntegros)
        stateMachineService.validateCanBeCertified(lot);

        cert.setEstado("APROBADO");
        cert.setNumeroCertificado(certNumber != null && !certNumber.trim().isEmpty() ? certNumber : "CS-2026-094182");
        cert.setFechaEmision(LocalDateTime.now());
        cert.setFechaVencimiento(LocalDateTime.now().plusMonths(6));
        cert.setPdfUrl("/documents/SANIPES_" + lot.getCodigo() + ".pdf");

        SanitaryCertification saved = certificationRepository.save(cert);

        stateMachineService.transition(lot, LotStatus.CERTIFIED, userEmail, "LOGISTICA",
                "Certificado Sanitario APROBADO por SANIPES: " + cert.getNumeroCertificado());

        return saved;
    }

    public Lot enableForDispatch(Long lotId, String userEmail) {
        return lotConcurrencyLockRegistry.executeWithLotLock(lotId, () ->
                txTemplate().execute(status -> enableForDispatchInternal(lotId, userEmail))
        );
    }

    private Lot enableForDispatchInternal(Long lotId, String userEmail) {
        Lot lot = lotRepository.findById(lotId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Lote no encontrado con ID: " + lotId));

        stateMachineService.validateCanBeReadyForDispatch(lot);

        return stateMachineService.transition(lot, LotStatus.READY_FOR_DISPATCH, userEmail, "LOGISTICA",
                "Lote habilitado y transferido a cola de Despacho de Exportación");
    }
}
