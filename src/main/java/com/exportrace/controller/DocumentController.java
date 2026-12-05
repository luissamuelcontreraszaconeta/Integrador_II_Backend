package com.exportrace.controller;

import com.exportrace.dto.LotDocumentDTO;
import com.exportrace.entity.Document;
import com.exportrace.service.DocumentService;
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

    @PostMapping(value = "/lot/{lotId}/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAnyRole('PRODUCCION', 'QA', 'LOGISTICA', 'ADMINISTRADOR', 'SUPERADMIN')")
    public ResponseEntity<LotDocumentDTO> uploadDocumentFile(
            @PathVariable Long lotId,
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "tipo", required = false, defaultValue = "DECLARACION_JURADA") String tipo,
            Authentication authentication) {
        String email = authentication != null ? authentication.getName() : "sistema@exportrace.pe";
        String role = authentication != null && !authentication.getAuthorities().isEmpty()
                ? authentication.getAuthorities().iterator().next().getAuthority().replace("ROLE_", "")
                : "PRODUCCION";
        return ResponseEntity.ok(documentService.uploadDocumentFile(lotId, file, tipo, email, role));
    }

    @PostMapping("/lot/{lotId}")
    @PreAuthorize("hasAnyRole('PRODUCCION', 'QA', 'LOGISTICA', 'ADMINISTRADOR', 'SUPERADMIN')")
    public ResponseEntity<LotDocumentDTO> uploadDocumentMetadata(
            @PathVariable Long lotId,
            @RequestBody Document docReq,
            Authentication authentication) {
        String email = authentication != null ? authentication.getName() : "sistema@exportrace.pe";
        String role = authentication != null && !authentication.getAuthorities().isEmpty()
                ? authentication.getAuthorities().iterator().next().getAuthority().replace("ROLE_", "")
                : "PRODUCCION";
        return ResponseEntity.ok(documentService.uploadDocumentMetadata(lotId, docReq, email, role));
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
