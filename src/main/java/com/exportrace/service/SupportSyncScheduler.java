package com.exportrace.service;

import com.exportrace.config.JiraProperties;
import com.exportrace.entity.IncidentReport;
import com.exportrace.entity.ServiceRequest;
import com.exportrace.entity.SupportAttachment;
import com.exportrace.entity.enums.JiraSyncStatus;
import com.exportrace.entity.enums.SupportEntityType;
import com.exportrace.repository.IncidentReportRepository;
import com.exportrace.repository.ServiceRequestRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Orquestador programado de reintentos para tickets y evidencias pendientes hacia Jira Service Management.
 * La programación automática (@EnableScheduling) solo se activa cuando jira.sync-scheduler.enabled=true;
 * el método runPendingSyncCycle() también puede invocarse de forma determinística en pruebas automatizadas.
 */
@Service
public class SupportSyncScheduler {

    private static final Logger log = LoggerFactory.getLogger(SupportSyncScheduler.class);
    private static final int MAX_AUTO_TICKET_ATTEMPTS = 10;

    @Configuration
    @EnableScheduling
    @ConditionalOnProperty(name = "jira.sync-scheduler.enabled", havingValue = "true")
    public static class SchedulingActivationConfig {
    }

    @Autowired
    private JiraProperties jiraProperties;

    @Autowired
    private IncidentReportRepository incidentReportRepository;

    @Autowired
    private ServiceRequestRepository serviceRequestRepository;

    @Autowired
    private IncidentSyncService incidentSyncService;

    @Autowired
    private ServiceRequestSyncService serviceRequestSyncService;

    @Autowired
    private SupportAttachmentService supportAttachmentService;

    @Scheduled(fixedDelayString = "${jira.sync-scheduler.fixed-delay-ms:120000}")
    public void scheduledRetryTick() {
        if (!jiraProperties.isEnabled()) {
            return;
        }
        runPendingSyncCycle();
    }

    /**
     * Ejecuta un ciclo controlado de reintentos:
     * 1. Incidencias y Solicitudes pendientes/en reintento sin jiraIssueKey.
     * 2. Evidencias pendientes/en reintento cuyo ticket ya posee jiraIssueKey.
     */
    public int runPendingSyncCycle() {
        if (!jiraProperties.isEnabled()) {
            return 0;
        }
        int processed = 0;

        // 1. Reintentar incidencias pendientes/retry_pending sin ticket en Jira
        List<IncidentReport> allIncidents = incidentReportRepository.findAllByOrderByCreatedAtDesc();
        for (IncidentReport inc : allIncidents) {
            if ((inc.getJiraIssueKey() == null || inc.getJiraIssueKey().isBlank())
                    && EnumSet.of(JiraSyncStatus.PENDING, JiraSyncStatus.RETRY_PENDING).contains(inc.getSyncStatus())
                    && (inc.getSyncAttempts() == null || inc.getSyncAttempts() < MAX_AUTO_TICKET_ATTEMPTS)) {
                try {
                    incidentSyncService.syncIncident(inc.getId(), null, "SISTEMA_SCHEDULER", "SISTEMA", null);
                    processed++;
                } catch (Exception ex) {
                    log.warn("[SupportSyncScheduler] Reintento automático fallido para incidencia {}: {}",
                            inc.getCode(), ex.getMessage());
                }
            }
        }

        // 2. Reintentar solicitudes de servicio pendientes/retry_pending sin ticket en Jira
        List<ServiceRequest> allRequests = serviceRequestRepository.findAllByOrderByCreatedAtDesc();
        for (ServiceRequest sr : allRequests) {
            if ((sr.getJiraIssueKey() == null || sr.getJiraIssueKey().isBlank())
                    && EnumSet.of(JiraSyncStatus.PENDING, JiraSyncStatus.RETRY_PENDING).contains(sr.getSyncStatus())
                    && (sr.getSyncAttempts() == null || sr.getSyncAttempts() < MAX_AUTO_TICKET_ATTEMPTS)) {
                try {
                    serviceRequestSyncService.syncServiceRequest(sr.getId(), null, "SISTEMA_SCHEDULER", "SISTEMA", null);
                    processed++;
                } catch (Exception ex) {
                    log.warn("[SupportSyncScheduler] Reintento automático fallido para solicitud {}: {}",
                            sr.getCode(), ex.getMessage());
                }
            }
        }

        // 3. Reintentar evidencias pendientes de tickets ya sincronizados
        List<SupportAttachment> dueAttachments = supportAttachmentService.findRetryDueAttachments();
        Set<String> processedEntities = new LinkedHashSet<>();
        for (SupportAttachment att : dueAttachments) {
            String key = att.getEntityType().name() + ":" + att.getEntityId();
            if (!processedEntities.add(key)) {
                continue;
            }
            try {
                String ticketCode = resolveTicketCode(att.getEntityType(), att.getEntityId());
                supportAttachmentService.syncPendingAttachmentsForEntity(
                        att.getEntityType(),
                        att.getEntityId(),
                        ticketCode,
                        att.getJiraIssueKey(),
                        null,
                        "SISTEMA_SCHEDULER",
                        "SISTEMA",
                        null
                );
                processed++;
            } catch (Exception ex) {
                log.warn("[SupportSyncScheduler] Reintento automático de evidencia fallido para {}: {}",
                        key, ex.getMessage());
            }
        }

        return processed;
    }

    private String resolveTicketCode(SupportEntityType entityType, Long entityId) {
        if (entityType == SupportEntityType.INCIDENT) {
            return incidentReportRepository.findById(entityId).map(IncidentReport::getCode).orElse("INC-" + entityId);
        }
        return serviceRequestRepository.findById(entityId).map(ServiceRequest::getCode).orElse("SR-" + entityId);
    }
}
