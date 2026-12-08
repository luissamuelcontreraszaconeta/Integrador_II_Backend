package com.exportrace.controller;

import com.exportrace.dto.ColdChainIncidentDTO;
import com.exportrace.dto.ColdChainRecordDTO;
import com.exportrace.dto.ColdChainSummaryDTO;
import com.exportrace.dto.QaEvaluateIncidentRequestDTO;
import com.exportrace.dto.ResolveIncidentRequestDTO;
import com.exportrace.dto.ThermalProfileDTO;
import com.exportrace.service.ColdChainService;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/cold-chain")
public class ColdChainController {

    @Autowired
    private ColdChainService coldChainService;

    @GetMapping("/lot/{lotId}")
    @PreAuthorize("hasAuthority('COLD_CHAIN_VIEW') or hasAuthority('LOTS_VIEW') or hasAnyRole('QA', 'LOGISTICA', 'PRODUCCION', 'GERENCIA', 'ADMINISTRADOR', 'SUPERADMIN')")
    public ResponseEntity<List<ColdChainRecordDTO>> getLogsByLotId(@PathVariable String lotId) {
        return ResponseEntity.ok(coldChainService.getLogsByLotIdentifier(lotId));
    }

    @GetMapping("/lot/{lotId}/profile")
    @PreAuthorize("hasAuthority('COLD_CHAIN_VIEW') or hasAuthority('LOTS_VIEW') or hasAnyRole('QA', 'LOGISTICA', 'PRODUCCION', 'GERENCIA', 'ADMINISTRADOR', 'SUPERADMIN')")
    public ResponseEntity<ThermalProfileDTO> getThermalProfile(@PathVariable String lotId) {
        return ResponseEntity.ok(coldChainService.getThermalProfileByIdentifier(lotId));
    }

    @GetMapping("/lot/{lotId}/incidents")
    @PreAuthorize("hasAuthority('COLD_CHAIN_VIEW') or hasAuthority('LOTS_VIEW') or hasAnyRole('QA', 'LOGISTICA', 'PRODUCCION', 'GERENCIA', 'ADMINISTRADOR', 'SUPERADMIN')")
    public ResponseEntity<List<ColdChainIncidentDTO>> getIncidentsByLotId(@PathVariable String lotId) {
        return ResponseEntity.ok(coldChainService.getIncidentsByLotIdentifier(lotId));
    }

    @GetMapping("/lot/{lotId}/summary")
    @PreAuthorize("hasAuthority('COLD_CHAIN_VIEW') or hasAuthority('LOTS_VIEW') or hasAnyRole('QA', 'LOGISTICA', 'PRODUCCION', 'GERENCIA', 'ADMINISTRADOR', 'SUPERADMIN')")
    public ResponseEntity<ColdChainSummaryDTO> getSummaryByLotId(@PathVariable String lotId) {
        return ResponseEntity.ok(coldChainService.getSummaryByLotIdentifier(lotId));
    }

    private String extractPrimaryRole(Authentication authentication) {
        if (authentication == null || authentication.getAuthorities() == null) {
            return "QA";
        }
        return authentication.getAuthorities().stream()
                .map(a -> a.getAuthority())
                .filter(a -> a != null && a.startsWith("ROLE_"))
                .map(a -> a.replace("ROLE_", ""))
                .findFirst()
                .orElseGet(() -> authentication.getAuthorities().stream()
                        .map(a -> a.getAuthority().replace("ROLE_", ""))
                        .findFirst()
                        .orElse("QA"));
    }

    @PostMapping("/lot/{lotId}")
    @PreAuthorize("hasAuthority('COLD_CHAIN_MANAGE') or hasAnyRole('ADMINISTRADOR', 'SUPERADMIN')")
    public ResponseEntity<ColdChainRecordDTO> addLog(
            @PathVariable String lotId,
            @RequestBody ColdChainRecordDTO dto,
            Authentication authentication) {
        String email = authentication != null ? authentication.getName() : "qa@exportrace.pe";
        String role = extractPrimaryRole(authentication);
        Long resolvedId = coldChainService.findLotByIdentifier(lotId).getId();
        ColdChainRecordDTO saved = coldChainService.addTemperatureLog(resolvedId, dto, email, role);
        return ResponseEntity.ok(saved);
    }

    @PostMapping("/incidents/{incidentId}/review")
    @PreAuthorize("hasAnyRole('QA', 'ADMINISTRADOR', 'SUPERADMIN')")
    public ResponseEntity<ColdChainIncidentDTO> reviewIncident(
            @PathVariable Long incidentId,
            @RequestBody(required = false) Map<String, String> body,
            Authentication authentication) {
        String email = authentication != null ? authentication.getName() : "qa@exportrace.pe";
        String role = extractPrimaryRole(authentication);
        String notes = body != null ? body.get("notes") : null;
        return ResponseEntity.ok(coldChainService.reviewIncident(incidentId, email, role, notes));
    }

    @PostMapping("/incidents/{incidentId}/resolve")
    @PreAuthorize("hasAnyRole('QA', 'LOGISTICA', 'ADMINISTRADOR', 'SUPERADMIN')")
    public ResponseEntity<ColdChainIncidentDTO> resolveIncident(
            @PathVariable Long incidentId,
            @Valid @RequestBody ResolveIncidentRequestDTO request,
            Authentication authentication) {
        String email = authentication != null ? authentication.getName() : "qa@exportrace.pe";
        String role = extractPrimaryRole(authentication);
        return ResponseEntity.ok(coldChainService.resolveIncident(incidentId, request, email, role));
    }

    @PostMapping("/incidents/{incidentId}/qa-evaluate")
    @PreAuthorize("hasAuthority('COLD_CHAIN_QA_EVALUATE')")
    public ResponseEntity<ColdChainIncidentDTO> evaluateIncidentByQa(
            @PathVariable Long incidentId,
            @Valid @RequestBody QaEvaluateIncidentRequestDTO request,
            Authentication authentication) {
        String email = authentication != null ? authentication.getName() : "qa@exportrace.pe";
        String role = extractPrimaryRole(authentication);
        boolean hasAuthority = authentication != null && authentication.getAuthorities() != null
                && authentication.getAuthorities().stream()
                .anyMatch(a -> "COLD_CHAIN_QA_EVALUATE".equals(a.getAuthority()));
        return ResponseEntity.ok(coldChainService.evaluateIncidentByQa(incidentId, request, email, role, hasAuthority));
    }

    @PostMapping("/lot/{lotId}/resolve-alert")
    @PreAuthorize("hasAnyRole('QA', 'LOGISTICA', 'ADMINISTRADOR', 'SUPERADMIN')")
    public ResponseEntity<?> resolveLatestAlert(
            @PathVariable String lotId,
            @Valid @RequestBody ResolveIncidentRequestDTO request,
            Authentication authentication) {
        String email = authentication != null ? authentication.getName() : "qa@exportrace.pe";
        String role = extractPrimaryRole(authentication);
        
        List<ColdChainIncidentDTO> incidents = coldChainService.getIncidentsByLotIdentifier(lotId);
        ColdChainIncidentDTO active = incidents.stream()
                .filter(i -> "ACTIVE".equalsIgnoreCase(i.getStatus()) || "UNDER_REVIEW".equalsIgnoreCase(i.getStatus()))
                .findFirst()
                .orElse(null);

        if (active == null) {
            return ResponseEntity.ok(Map.of("message", "No existen incidencias activas de cadena de frío para este lote."));
        }

        ColdChainIncidentDTO resolved = coldChainService.resolveIncident(Long.valueOf(active.getId()), request, email, role);
        return ResponseEntity.ok(resolved);
    }
}
