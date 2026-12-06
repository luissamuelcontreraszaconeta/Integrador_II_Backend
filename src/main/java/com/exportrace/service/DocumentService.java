package com.exportrace.service;

import com.exportrace.dto.LotDocumentDTO;
import com.exportrace.entity.Document;
import com.exportrace.entity.Lot;
import com.exportrace.entity.LotStatus;
import com.exportrace.repository.DocumentRepository;
import com.exportrace.repository.LotRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;

@Service
public class DocumentService {

    /**
     * Tipos documentales obligatorios aprobados (OBS-RC3-02 Opción A) para habilitar
     * READY_FOR_CERTIFICATION y para iniciar certificación sanitaria SANIPES.
     */
    public static final List<String> REQUIRED_CERTIFICATION_DOC_TYPES = List.of(
            "DECLARACION_JURADA",
            "TICKET_PESAJE"
    );

    @Autowired
    private DocumentRepository documentRepository;

    @Autowired
    private LotRepository lotRepository;

    @Autowired
    private FileStorageService fileStorageService;

    @Autowired
    private AuditService auditService;

    public List<LotDocumentDTO> getDocumentsByLotId(Long lotId) {
        return documentRepository.findByLoteIdOrderByFechaSubidaDesc(lotId).stream()
                .map(LotDocumentDTO::new)
                .toList();
    }

    public List<LotDocumentDTO> getActiveDocumentsByLotId(Long lotId) {
        return documentRepository.findByLoteIdAndActiveTrue(lotId).stream()
                .map(LotDocumentDTO::new)
                .toList();
    }

    public Document getDocumentById(Long documentId) {
        return documentRepository.findById(documentId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Documento no encontrado con ID: " + documentId));
    }

    /**
     * Carga y versionamiento seguro de documentos PDF con validación de magic bytes (RF-27, BR-P0-003, CASO 10, CASO 11)
     */
    @Transactional
    public LotDocumentDTO uploadDocumentFile(Long lotId, MultipartFile file, String tipo, String userEmail, String userRole) {
        Lot lot = lotRepository.findById(lotId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Lote no encontrado con ID: " + lotId));

        validateLotStateForDocumentUpload(lot);

        String docType = tipo != null && !tipo.isBlank() ? tipo.trim().toUpperCase() : "DECLARACION_JURADA";

        // 1. Guardar archivo físico validando Magic Bytes (%PDF-) y calculando SHA-256
        FileStorageService.StoredFile storedFile = fileStorageService.storeDocument(file, "documents/lot_" + lotId);

        // 2. Gestionar versionamiento inmutable
        List<Document> existingVersions = documentRepository.findByLoteIdAndTipoOrderByVersionDesc(lotId, docType);
        int nextVersion = 1;
        if (!existingVersions.isEmpty()) {
            nextVersion = existingVersions.get(0).getVersion() + 1;
            // Archivar versiones previas sin borrarlas
            for (Document prev : existingVersions) {
                prev.setActive(false);
            }
            documentRepository.saveAll(existingVersions);
        }

        // 3. Crear entidad Document
        Document doc = new Document();
        doc.setLote(lot);
        doc.setNombre(storedFile.originalFileName());
        doc.setTipo(docType);
        doc.setVersion(nextVersion);
        doc.setSha256(storedFile.sha256());
        doc.setMimeType("application/pdf");
        doc.setFileSize(storedFile.fileSize());
        doc.setFilePath(storedFile.relativeStoragePath());
        doc.setUrl("/api/documents/download/" + storedFile.storedFileName());
        doc.setActive(true);
        doc.setSubidoPor(userEmail != null ? userEmail : "sistema@exportrace.pe");
        doc.setFechaSubida(LocalDateTime.now());

        Document savedDoc = documentRepository.save(doc);
        savedDoc.setUrl("/api/documents/" + savedDoc.getId() + "/download");
        savedDoc = documentRepository.save(savedDoc);

        // 4. Auditoría forense inmutable
        String auditAction = nextVersion > 1 ? "DOCUMENT_VERSION_CREATED" : "DOCUMENT_UPLOADED";
        auditService.logAction(
                auditAction,
                "DOCUMENTACION",
                "Document",
                savedDoc.getId().toString(),
                "Documento " + docType + " v" + nextVersion + " cargado para lote " + lot.getCodigo() + " (SHA-256: " + storedFile.sha256() + ")",
                userEmail != null ? userEmail : "SYSTEM",
                userRole != null ? userRole : "PRODUCCION"
        );

        return new LotDocumentDTO(savedDoc);
    }

    /**
     * Carga de metadata de documento (compatibilidad REST y fixtures)
     */
    @Transactional
    public LotDocumentDTO uploadDocumentMetadata(Long lotId, Document docReq, String userEmail, String userRole) {
        Lot lot = lotRepository.findById(lotId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Lote no encontrado con ID: " + lotId));

        validateLotStateForDocumentUpload(lot);

        String docType = docReq.getTipo() != null && !docReq.getTipo().isBlank() ? docReq.getTipo().trim().toUpperCase() : "DECLARACION_JURADA";

        List<Document> existingVersions = documentRepository.findByLoteIdAndTipoOrderByVersionDesc(lotId, docType);
        int nextVersion = 1;
        if (!existingVersions.isEmpty()) {
            nextVersion = existingVersions.get(0).getVersion() + 1;
            for (Document prev : existingVersions) {
                prev.setActive(false);
            }
            documentRepository.saveAll(existingVersions);
        }

        Document doc = new Document();
        doc.setLote(lot);
        doc.setNombre(docReq.getNombre() != null ? docReq.getNombre() : "documento_" + docType.toLowerCase() + ".pdf");
        doc.setTipo(docType);
        doc.setVersion(nextVersion);
        doc.setUrl(docReq.getUrl() != null ? docReq.getUrl() : "/documents/" + doc.getNombre());
        doc.setSha256(docReq.getSha256() != null ? docReq.getSha256() : "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
        doc.setMimeType("application/pdf");
        doc.setFileSize(docReq.getFileSize() != null ? docReq.getFileSize() : 2500000L);
        doc.setActive(true);
        doc.setSubidoPor(userEmail != null ? userEmail : (docReq.getSubidoPor() != null ? docReq.getSubidoPor() : "sistema@exportrace.pe"));
        doc.setFechaSubida(LocalDateTime.now());

        Document savedDoc = documentRepository.save(doc);

        String auditAction = nextVersion > 1 ? "DOCUMENT_VERSION_CREATED" : "DOCUMENT_UPLOADED";
        auditService.logAction(
                auditAction,
                "DOCUMENTACION",
                "Document",
                savedDoc.getId().toString(),
                "Metadata documento " + docType + " v" + nextVersion + " registrada para lote " + lot.getCodigo(),
                userEmail != null ? userEmail : "SYSTEM",
                userRole != null ? userRole : "PRODUCCION"
        );

        return new LotDocumentDTO(savedDoc);
    }

    public record DocumentDownload(Document document, Resource resource, String integrityStatus) {}

    public record DocumentVerificationResult(
            Long documentId,
            String name,
            String availabilityStatus,
            String integrityStatus,
            String registeredSha256,
            String computedSha256,
            String message
    ) {}

    public DocumentDownload downloadDocumentById(Long documentId) {
        Document doc = getDocumentById(documentId);
        if (doc.getFilePath() == null || doc.getFilePath().trim().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                    "El documento '" + doc.getNombre() + "' no tiene un archivo físico disponible para descarga.");
        }
        Resource resource = fileStorageService.loadFileAsResource(doc.getFilePath());
        String integrityStatus = "UNCHECKED";
        if (doc.getSha256() != null && !doc.getSha256().trim().isEmpty()) {
            try (java.io.InputStream is = resource.getInputStream()) {
                String actualSha = fileStorageService.calculateSha256(is);
                if (doc.getSha256().equalsIgnoreCase(actualSha)) {
                    integrityStatus = "VERIFIED";
                } else {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "ALERTA DE INTEGRIDAD: El archivo '" + doc.getNombre() + "' no coincide con el hash SHA-256 registrado.");
                }
            } catch (ResponseStatusException rse) {
                throw rse;
            } catch (Exception e) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                        "No se pudo verificar la integridad del documento en almacenamiento persistente.");
            }
        }
        return new DocumentDownload(doc, resource, integrityStatus);
    }

    /**
     * Verificación bajo demanda (1 documento) de disponibilidad física e integridad SHA-256.
     * Evita consultas masivas a almacenamiento externo durante el listado del lote (OBS-RC3-01).
     */
    public DocumentVerificationResult verifyDocument(Long documentId) {
        Document doc = getDocumentById(documentId);
        String registeredSha = doc.getSha256();
        if (doc.getFilePath() == null || doc.getFilePath().trim().isEmpty()) {
            return new DocumentVerificationResult(
                    doc.getId(), doc.getNombre(),
                    "UNAVAILABLE", "UNAVAILABLE",
                    registeredSha, null,
                    "Registro documental histórico sin archivo físico asociado."
            );
        }

        Resource resource;
        try {
            resource = fileStorageService.loadFileAsResource(doc.getFilePath());
        } catch (ResponseStatusException rse) {
            if (rse.getStatusCode().value() == 404) {
                return new DocumentVerificationResult(
                        doc.getId(), doc.getNombre(),
                        "UNAVAILABLE", "UNAVAILABLE",
                        registeredSha, null,
                        "El archivo físico no existe en almacenamiento persistente. Puede regularizarlo cargando una nueva versión."
                );
            }
            if (rse.getStatusCode().value() == 503) {
                return new DocumentVerificationResult(
                        doc.getId(), doc.getNombre(),
                        "STORAGE_UNAVAILABLE", "STORAGE_UNAVAILABLE",
                        registeredSha, null,
                        "El almacenamiento persistente es temporalmente inaccesible. Intente verificar nuevamente más tarde."
                );
            }
            throw rse;
        }

        if (registeredSha == null || registeredSha.trim().isEmpty()) {
            return new DocumentVerificationResult(
                    doc.getId(), doc.getNombre(),
                    "AVAILABLE", "UNCHECKED",
                    null, null,
                    "Archivo disponible, pero sin hash SHA-256 registrado en metadatos."
            );
        }

        try (java.io.InputStream is = resource.getInputStream()) {
            String computedSha = fileStorageService.calculateSha256(is);
            if (registeredSha.equalsIgnoreCase(computedSha)) {
                return new DocumentVerificationResult(
                        doc.getId(), doc.getNombre(),
                        "AVAILABLE", "VERIFIED",
                        registeredSha, computedSha,
                        "Archivo disponible e integridad criptográfica SHA-256 verificada."
                );
            }
            return new DocumentVerificationResult(
                    doc.getId(), doc.getNombre(),
                    "AVAILABLE", "COMPROMISED",
                    registeredSha, computedSha,
                    "ALERTA: El archivo existe pero su hash SHA-256 no coincide con el registrado en metadatos."
            );
        } catch (Exception e) {
            return new DocumentVerificationResult(
                    doc.getId(), doc.getNombre(),
                    "STORAGE_UNAVAILABLE", "STORAGE_UNAVAILABLE",
                    registeredSha, null,
                    "No se pudo leer el contenido binario para verificar integridad."
            );
        }
    }

    /**
     * Regla centralizada P0 (OBS-RC3-02 Opción A):
     * Exige que el lote cuente con al menos una versión ACTIVA, con archivo físico disponible
     * e integridad SHA-256 verificada para CADA tipo documental obligatorio:
     *   - DECLARACION_JURADA
     *   - TICKET_PESAJE
     *
     * Si el almacenamiento persistente (p. ej. Cloudflare R2) está temporalmente inaccesible,
     * impide el avance con HTTP 503 SERVICE_UNAVAILABLE sin clasificar los archivos como perdidos.
     */
    public void validateRequiredCertificationDocuments(Lot lot) {
        if (lot == null || lot.getId() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Lote inválido para validación documental.");
        }

        List<Document> activeDocs = documentRepository.findByLoteId(lot.getId()).stream()
                .filter(d -> !Boolean.FALSE.equals(d.getActive()))
                .toList();

        java.util.List<String> failureReasons = new java.util.ArrayList<>();

        for (String requiredType : REQUIRED_CERTIFICATION_DOC_TYPES) {
            List<Document> candidates = activeDocs.stream()
                    .filter(d -> d.getTipo() != null && requiredType.equalsIgnoreCase(d.getTipo().trim()))
                    .sorted((a, b) -> Integer.compare(
                            b.getVersion() != null ? b.getVersion() : 0,
                            a.getVersion() != null ? a.getVersion() : 0))
                    .toList();

            if (candidates.isEmpty()) {
                failureReasons.add(requiredType + " (faltante o sin versión activa)");
                continue;
            }

            boolean satisfied = false;
            boolean sawCompromised = false;
            boolean sawUnavailable = false;
            boolean sawUnverifiedHash = false;

            for (Document candidate : candidates) {
                boolean hasValidMetadataRef = candidate.getFilePath() != null
                        && !candidate.getFilePath().trim().isEmpty()
                        && candidate.getFileSize() != null
                        && candidate.getFileSize() > 0
                        && candidate.getSha256() != null
                        && !candidate.getSha256().trim().isEmpty();

                if (!hasValidMetadataRef) {
                    sawUnavailable = true;
                    continue;
                }

                DocumentVerificationResult verification = verifyDocument(candidate.getId());
                if ("STORAGE_UNAVAILABLE".equals(verification.availabilityStatus())
                        || "STORAGE_UNAVAILABLE".equals(verification.integrityStatus())) {
                    throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                            "BLOQUEO P0: El almacenamiento persistente de documentos no está disponible temporalmente. No fue posible verificar la documentación obligatoria ("
                                    + requiredType + ") para el lote " + lot.getCodigo()
                                    + ". Los archivos no han sido marcados como perdidos; intente nuevamente cuando se restablezca el almacenamiento.");
                }
                if ("AVAILABLE".equals(verification.availabilityStatus())
                        && "VERIFIED".equals(verification.integrityStatus())) {
                    satisfied = true;
                    break;
                }
                if ("COMPROMISED".equals(verification.integrityStatus())) {
                    sawCompromised = true;
                } else if ("UNAVAILABLE".equals(verification.availabilityStatus())) {
                    sawUnavailable = true;
                } else {
                    sawUnverifiedHash = true;
                }
            }

            if (!satisfied) {
                if (sawCompromised) {
                    failureReasons.add(requiredType + " (integridad SHA-256 comprometida)");
                } else if (sawUnavailable) {
                    failureReasons.add(requiredType + " (archivo físico inexistente o registro ficticio)");
                } else if (sawUnverifiedHash) {
                    failureReasons.add(requiredType + " (integridad SHA-256 no verificada)");
                } else {
                    failureReasons.add(requiredType + " (no válido)");
                }
            }
        }

        if (!failureReasons.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "BLOQUEO P0: No se puede avanzar/iniciar certificación porque la documentación obligatoria del expediente digital está incompleta o no verificable. "
                            + "Se requieren versiones activas, disponibles e íntegras de DECLARACION_JURADA y TICKET_PESAJE. Detalle: "
                            + String.join("; ", failureReasons) + ".");
        }
    }

    public Resource downloadDocumentFile(String storedFileName) {
        if (storedFileName == null || storedFileName.trim().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Nombre de archivo no especificado.");
        }
        String cleanName = storedFileName.trim();
        if (cleanName.contains("..") || cleanName.contains("/") || cleanName.contains("\\")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Nombre de archivo inválido (ruta no permitida).");
        }
        Document byUrl = documentRepository.findFirstByUrlEndingWithOrderByFechaSubidaDesc("/" + cleanName)
                .orElse(null);
        if (byUrl != null && byUrl.getFilePath() != null && !byUrl.getFilePath().trim().isEmpty()) {
            return fileStorageService.loadFileAsResource(byUrl.getFilePath());
        }
        return fileStorageService.loadFileAsResource(cleanName, "documents");
    }

    private void validateLotStateForDocumentUpload(Lot lot) {
        LotStatus current = LotStatus.fromString(lot.getEstado());
        if (current == LotStatus.CERTIFIED || current == LotStatus.READY_FOR_DISPATCH || current == LotStatus.DISPATCHED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "BLOQUEO P0: No se pueden adjuntar ni modificar documentos para un lote en estado " + current.getEtiqueta() + ". El expediente está bloqueado para garantizar inmutabilidad.");
        }
        if (current == LotStatus.CANCELLED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "BLOQUEO P0: El lote " + lot.getCodigo() + " se encuentra ANULADO.");
        }
    }
}
