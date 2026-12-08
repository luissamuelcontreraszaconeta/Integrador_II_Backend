-- ============================================================================
-- ExporTrace RC.4 — Bloque A5 (OBS-RC4-03): Evidencias Centro de Soporte 1:N
-- Archivo: 11_migration_rc4_a5_support_attachments.sql
-- Motor objetivo: MySQL 8.0.x (PROBADO EN LABORATORIO AISLADO — NO APLICAR EN
--                 SMARTERASP.NET SIN AUTORIZACIÓN EXPLÍCITA DEL BLOQUE D)
-- ============================================================================
-- Reglas vinculantes:
--   1. Migración 100% aditiva, idempotente y retrocompatible con columnas legacy.
--   2. No altera ni elimina columnas existentes en incident_reports ni service_requests.
--   3. Permite múltiples evidencias por incidencia/solicitud con SHA-256, visibilidad
--      PUBLIC/INTERNAL, estado de sincronización individual, reintentos y jira_attachment_id.
--   4. Compatible con SPRING_JPA_HIBERNATE_DDL_AUTO=validate en Hibernate 6.4.
-- ============================================================================

CREATE TABLE IF NOT EXISTS `support_attachments` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `entity_type` VARCHAR(30) NOT NULL,
    `entity_id` BIGINT NOT NULL,
    `original_name` VARCHAR(255) NOT NULL,
    `stored_path` VARCHAR(500) NOT NULL,
    `mime_type` VARCHAR(100) NOT NULL,
    `file_size` BIGINT NOT NULL,
    `sha256` VARCHAR(64) NOT NULL,
    `visibility` VARCHAR(20) NOT NULL DEFAULT 'PUBLIC',
    `sync_status` VARCHAR(30) NOT NULL DEFAULT 'PENDING',
    `sync_attempts` INT NOT NULL DEFAULT 0,
    `next_retry_at` DATETIME(6) DEFAULT NULL,
    `last_sync_error` TEXT DEFAULT NULL,
    `jira_issue_key` VARCHAR(50) DEFAULT NULL,
    `jira_temp_attachment_id` VARCHAR(100) DEFAULT NULL,
    `jira_attachment_id` VARCHAR(100) DEFAULT NULL,
    `jira_synced_at` DATETIME(6) DEFAULT NULL,
    `uploaded_by_user_id` BIGINT NOT NULL,
    `uploaded_by_email` VARCHAR(150) NOT NULL,
    `created_at` DATETIME(6) NOT NULL,
    `updated_at` DATETIME(6) NOT NULL,
    `pii_purged` TINYINT(1) NOT NULL DEFAULT 0,
    `pii_purged_at` DATETIME(6) DEFAULT NULL,
    `pii_purge_ticket` VARCHAR(50) DEFAULT NULL,
    `version` BIGINT DEFAULT 0,
    PRIMARY KEY (`id`),
    CONSTRAINT `uk_support_att_entity_sha256` UNIQUE (`entity_type`, `entity_id`, `sha256`),
    KEY `idx_support_att_entity` (`entity_type`, `entity_id`),
    KEY `idx_support_att_sync_retry` (`sync_status`, `next_retry_at`),
    KEY `idx_support_att_jira_key` (`jira_issue_key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- Backfill idempotente de adjuntos legacy de incidencias (si existieran)
INSERT INTO `support_attachments` (
    `entity_type`, `entity_id`, `original_name`, `stored_path`, `mime_type`,
    `file_size`, `sha256`, `visibility`, `sync_status`, `sync_attempts`,
    `jira_issue_key`, `jira_synced_at`, `uploaded_by_user_id`, `uploaded_by_email`,
    `created_at`, `updated_at`, `pii_purged`, `version`
)
SELECT
    'INCIDENT',
    ir.id,
    COALESCE(NULLIF(ir.attachment_original_name, ''), 'evidencia-incidencia.png'),
    ir.attachment_stored_path,
    COALESCE(NULLIF(ir.attachment_mime_type, ''), 'application/octet-stream'),
    COALESCE(ir.attachment_size, 0),
    COALESCE(NULLIF(ir.attachment_sha256, ''), LOWER(SHA2(CONCAT('INC-', ir.id, '-', ir.attachment_stored_path), 256))),
    'PUBLIC',
    IF(COALESCE(ir.jira_attachment_synced, 0) = 1, 'SYNCED', 'PENDING'),
    IF(COALESCE(ir.jira_attachment_synced, 0) = 1, 1, 0),
    ir.jira_issue_key,
    IF(COALESCE(ir.jira_attachment_synced, 0) = 1, COALESCE(ir.jira_last_sync_at, ir.updated_at), NULL),
    ir.reporter_user_id,
    ir.reporter_email,
    ir.created_at,
    ir.updated_at,
    0,
    0
FROM incident_reports ir
WHERE ir.attachment_stored_path IS NOT NULL
  AND TRIM(ir.attachment_stored_path) <> ''
  AND NOT EXISTS (
      SELECT 1 FROM support_attachments sa
      WHERE sa.entity_type = 'INCIDENT' AND sa.entity_id = ir.id
  );

-- Backfill idempotente de adjuntos legacy de solicitudes de servicio (si existieran)
INSERT INTO `support_attachments` (
    `entity_type`, `entity_id`, `original_name`, `stored_path`, `mime_type`,
    `file_size`, `sha256`, `visibility`, `sync_status`, `sync_attempts`,
    `jira_issue_key`, `jira_synced_at`, `uploaded_by_user_id`, `uploaded_by_email`,
    `created_at`, `updated_at`, `pii_purged`, `version`
)
SELECT
    'SERVICE_REQUEST',
    sr.id,
    COALESCE(NULLIF(sr.attachment_original_name, ''), 'adjunto-solicitud.pdf'),
    sr.attachment_stored_path,
    COALESCE(NULLIF(sr.attachment_mime_type, ''), 'application/octet-stream'),
    COALESCE(sr.attachment_size, 0),
    COALESCE(NULLIF(sr.attachment_sha256, ''), LOWER(SHA2(CONCAT('SR-', sr.id, '-', sr.attachment_stored_path), 256))),
    'PUBLIC',
    IF(COALESCE(sr.jira_attachment_synced, 0) = 1, 'SYNCED', 'PENDING'),
    IF(COALESCE(sr.jira_attachment_synced, 0) = 1, 1, 0),
    sr.jira_issue_key,
    IF(COALESCE(sr.jira_attachment_synced, 0) = 1, COALESCE(sr.jira_last_sync_at, sr.updated_at), NULL),
    sr.requester_user_id,
    sr.requester_email,
    sr.created_at,
    sr.updated_at,
    0,
    0
FROM service_requests sr
WHERE sr.attachment_stored_path IS NOT NULL
  AND TRIM(sr.attachment_stored_path) <> ''
  AND NOT EXISTS (
      SELECT 1 FROM support_attachments sa
      WHERE sa.entity_type = 'SERVICE_REQUEST' AND sa.entity_id = sr.id
  );
