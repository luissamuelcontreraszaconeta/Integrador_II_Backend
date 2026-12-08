package com.exportrace.controller;

import com.exportrace.dto.AnnulDocumentRequestDTO;
import com.exportrace.dto.LotDocumentDTO;
import com.exportrace.dto.UpdateDocumentMetadataRequestDTO;
import com.exportrace.entity.Document;
import com.exportrace.service.DocumentService;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

@RestController
@RequestMapping("/api/documents")
public class DocumentController {

    @Autowired
    private DocumentService documentService;

    @GetMapping("/lot/{lotId}")
    @PreAuthorize("hasAuthority('LOTS_VIEW') or hasAnyRole('PRODUCCION', 'QA', 'LOGISTICA', 'GERENCIA', 'ADMINISTRADOR', 'SUPERADMIN')")
    public ResponseEntity<List<LotDocumentDTO>> getDocumentsByLotId(@PathVariable Long lotId) {
        return ResponseEntity.ok(documentService.getDocumentsByLotId(lotId));
    }

    @GetMapping("/lot/{lotId}/active")
    @PreAuthorize("hasAuthority('LOTS_VIEW') or hasAnyRole('PRODUCCION', 'QA', 'LOGISTICA', 'GERENCIA', 'ADMINISTRADOR', 'SUPERADMIN')")
    public ResponseEntity<List<LotDocumentDTO>> getActiveDocumentsByLotId(@PathVariable Long lotId) {
        return ResponseEntity.ok(documentService.getActiveDocumentsByLotId(lotId));
    }

    @GetMapping("/lot/{lotId}/history")
    @PreAuthorize("hasAuthority('LOTS_VIEW') or hasAuthority('AUDIT_VIEW') or hasAnyRole('PRODUCCION', 'QA', 'LOGISTICA', 'GERENCIA', 'ADMINISTRADOR', 'SUPERADMIN')")
    public ResponseEntity<List<LotDocumentDTO>> getDocumentHistoryByLotId(@PathVariable Long lotId) {
        return ResponseEntity.ok(documentService.getDocumentsByLotId(lotId));
    }

    private String extractPrimaryRole(Authentication authentication) {
        if (authentication == null || authentication.getAuthorities() == null) {
            return "PRODUCCION";
        }
        return authentication.getAuthorities().stream()
                .map(a -> a.getAuthority())
                .filter(a -> a != null && a.startsWith("ROLE_"))
                .map(a -> a.replace("ROLE_", ""))
                .findFirst()
                .orElseGet(() -> authentication.getAuthorities().stream()
                        .map(a -> a.getAuthority().replace("ROLE_", ""))
                        .findFirst()
                        .orElse("PRODUCCION"));
    }

    private boolean hasAuthority(Authentication authentication, String authority) {
        if (authentication == null || authentication.getAuthorities() == null) {
            return false;
        }
        return authentication.getAuthorities().stream()
                .anyMatch(a -> authority.equals(a.getAuthority()));
    }

    @PostMapping(value = "/lot/{lotId}/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAnyRole('PRODUCCION', 'QA', 'LOGISTICA', 'ADMINISTRADOR', 'SUPERADMIN')")
    public ResponseEntity<LotDocumentDTO> uploadDocumentFile(
            @PathVariable Long lotId,
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "tipo", required = false, defaultValue = "DECLARACION_JURADA") String tipo,
            @RequestParam(value = "replacementReason", required = false) String replacementReason,
            @RequestParam(value = "expectedDocumentId", required = false) Long expectedDocumentId,
            @RequestParam(value = "expectedLockVersion", required = false) Long expectedLockVersion,
            @RequestParam(value = "replace", required = false, defaultValue = "false") boolean replace,
            Authentication authentication) {
        String email = authentication != null ? authentication.getName() : "sistema@exportrace.pe";
        String role = extractPrimaryRole(authentication);
        boolean canAnnul = hasAuthority(authentication, "DOCUMENT_ANNUL");
        return ResponseEntity.ok(documentService.uploadDocumentFile(
                lotId, file, tipo, email, role, replacementReason, expectedDocumentId, expectedLockVersion, replace, canAnnul));
    }

    @PatchMapping("/{documentId}/metadata")
    @PreAuthorize("hasAnyRole('PRODUCCION', 'QA', 'LOGISTICA', 'ADMINISTRADOR', 'SUPERADMIN')")
    public ResponseEntity<LotDocumentDTO> updateDocumentMetadata(
            @PathVariable Long documentId,
            @Valid @RequestBody UpdateDocumentMetadataRequestDTO request,
            Authentication authentication) {
        String email = authentication != null ? authentication.getName() : "sistema@exportrace.pe";
        String role = extractPrimaryRole(authentication);
        boolean canAnnul = hasAuthority(authentication, "DOCUMENT_ANNUL");
        return ResponseEntity.ok(documentService.updateDocumentMetadata(documentId, request, email, role, canAnnul));
    }

    /**
     * Endpoint legacy deshabilitado por seguridad (RC.4 separación de funciones):
     * impide registrar metadatos sin archivo PDF real que invalidarían un documento P0 vigente
     * produciendo un efecto equivalente a la anulación sin permiso DOCUMENT_ANNUL.
     */
    @PostMapping("/lot/{lotId}")
    @PreAuthorize("hasAnyRole('PRODUCCION', 'QA', 'LOGISTICA', 'ADMINISTRADOR', 'SUPERADMIN')")
    public ResponseEntity<java.util.Map<String, Object>> uploadDocumentMetadata(
            @PathVariable Long lotId,
            @RequestBody(required = false) Document docReq,
            Authentication authentication) {
        return ResponseEntity.status(org.springframework.http.HttpStatus.GONE).body(java.util.Map.of(
                "status", 410,
                "error", "LEGACY_ENDPOINT_DISABLED",
                "message", "Endpoint legacy deshabilitado por seguridad: toda carga documental debe enviar un archivo PDF real mediante POST /api/documents/lot/{lotId}/upload."
        ));
    }

    /**
     * Anulación lógica documental protegida por permiso granular RBAC DOCUMENT_ANNUL (OBS-RC4-01 / Bloque A2).
     */
    @PostMapping("/{documentId}/annul")
    @PreAuthorize("hasAuthority('DOCUMENT_ANNUL')")
    public ResponseEntity<LotDocumentDTO> annulDocument(
            @PathVariable Long documentId,
            @Valid @RequestBody AnnulDocumentRequestDTO request,
            Authentication authentication) {
        String email = authentication != null ? authentication.getName() : "sistema@exportrace.pe";
        String role = extractPrimaryRole(authentication);
        return ResponseEntity.ok(documentService.annulDocument(documentId, request, email, role));
    }

    @GetMapping("/{documentId}/download")
    @PreAuthorize("hasAuthority('LOTS_VIEW') or hasAnyRole('PRODUCCION', 'QA', 'LOGISTICA', 'GERENCIA', 'ADMINISTRADOR', 'SUPERADMIN')")
    public ResponseEntity<Resource> downloadDocumentById(@PathVariable Long documentId) {
        DocumentService.DocumentDownload download = documentService.downloadDocumentById(documentId);
        String safeFileName = sanitizeFilenameForHeader(download.document().getNombre());
        MediaType mediaType = MediaType.APPLICATION_PDF;
        if (download.document().getMimeType() != null) {
            try {
                mediaType = MediaType.parseMediaType(download.document().getMimeType());
            } catch (Exception ignored) {}
        }
        return ResponseEntity.ok()
                .contentType(mediaType)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + safeFileName + "\"")
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .header("X-Document-Availability", "AVAILABLE")
                .header("X-Document-Integrity", download.integrityStatus())
                .body(download.resource());
    }

    @GetMapping("/{documentId}/verify")
    @PreAuthorize("hasAuthority('LOTS_VIEW') or hasAnyRole('PRODUCCION', 'QA', 'LOGISTICA', 'GERENCIA', 'ADMINISTRADOR', 'SUPERADMIN')")
    public ResponseEntity<DocumentService.DocumentVerificationResult> verifyDocument(@PathVariable Long documentId) {
        return ResponseEntity.ok(documentService.verifyDocument(documentId));
    }

    @GetMapping("/download/{fileName:.+}")
    @PreAuthorize("hasAuthority('LOTS_VIEW') or hasAnyRole('PRODUCCION', 'QA', 'LOGISTICA', 'GERENCIA', 'ADMINISTRADOR', 'SUPERADMIN')")
    public ResponseEntity<Resource> downloadDocument(@PathVariable String fileName) {
        Resource resource = documentService.downloadDocumentFile(fileName);
        String safeFileName = sanitizeFilenameForHeader(resource.getFilename() != null ? resource.getFilename() : fileName);
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + safeFileName + "\"")
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .body(resource);
    }

    private String sanitizeFilenameForHeader(String rawName) {
        if (rawName == null || rawName.isBlank()) {
            return "documento.pdf";
        }
        return rawName.replaceAll("[^a-zA-Z0-9._-]", "_");
    }
}
