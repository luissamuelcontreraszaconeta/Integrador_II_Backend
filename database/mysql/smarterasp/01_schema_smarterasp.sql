-- ============================================================================
-- EXPORTRACE - ESQUEMA CANÓNICO MYSQL 8.0+ PARA SMARTERASP.NET (phpMyAdmin)
-- Archivo: database/mysql/smarterasp/01_schema_smarterasp.sql
-- Servidor destino: mysql5049.site4now.net
-- Base de datos asignada: db_ad18ce_exportracebd
-- Motor: InnoDB | Charset: utf8mb4 | Collation: utf8mb4_unicode_ci
-- Total de tablas: 23 tablas reales del dominio ExporTrace
--
-- NOTA DE COMPATIBILIDAD PHPMYADMIN / HOSTING COMPARTIDO:
-- 1. Seleccionar primero la base `db_ad18ce_exportracebd` en el panel izquierdo
--    de phpMyAdmin antes de usar la pestaña "Importar".
-- 2. Este script NO contiene CREATE DATABASE, DROP DATABASE, DROP TABLE,
--    GRANT, SET GLOBAL ni referencias al esquema local `exportrace_db`.
-- ============================================================================

SET NAMES utf8mb4;
SET FOREIGN_KEY_CHECKS = 0;

-- ----------------------------------------------------------------------------
-- 1. modules (Entidad: com.exportrace.entity.Module)
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `modules` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `activo` TINYINT(1) DEFAULT 1,
    `codigo` VARCHAR(255) NOT NULL,
    `descripcion` VARCHAR(255) DEFAULT NULL,
    `icono` VARCHAR(255) DEFAULT NULL,
    `nombre` VARCHAR(255) NOT NULL,
    `orden` INT DEFAULT 0,
    `ruta` VARCHAR(255) NOT NULL,
    PRIMARY KEY (`id`),
    CONSTRAINT `uk_modules_codigo` UNIQUE (`codigo`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ----------------------------------------------------------------------------
-- 2. roles (Entidad: com.exportrace.entity.Role)
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `roles` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `activo` TINYINT(1) DEFAULT 1,
    `descripcion` VARCHAR(255) DEFAULT NULL,
    `nombre` VARCHAR(255) NOT NULL,
    PRIMARY KEY (`id`),
    CONSTRAINT `uk_roles_nombre` UNIQUE (`nombre`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ----------------------------------------------------------------------------
-- 3. permissions (Entidad: com.exportrace.entity.Permission)
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `permissions` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `activo` TINYINT(1) DEFAULT 1,
    `codigo` VARCHAR(255) NOT NULL,
    `descripcion` VARCHAR(255) DEFAULT NULL,
    `nombre` VARCHAR(255) NOT NULL,
    `module_id` BIGINT DEFAULT NULL,
    PRIMARY KEY (`id`),
    CONSTRAINT `uk_permissions_codigo` UNIQUE (`codigo`),
    KEY `idx_permissions_module_id` (`module_id`),
    CONSTRAINT `fk_permissions_module` FOREIGN KEY (`module_id`) REFERENCES `modules` (`id`) ON DELETE SET NULL ON UPDATE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ----------------------------------------------------------------------------
-- 4. role_permissions (JoinTable ManyToMany Role <-> Permission)
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `role_permissions` (
    `role_id` BIGINT NOT NULL,
    `permission_id` BIGINT NOT NULL,
    PRIMARY KEY (`role_id`, `permission_id`),
    KEY `idx_role_permissions_permission_id` (`permission_id`),
    CONSTRAINT `fk_role_permissions_role` FOREIGN KEY (`role_id`) REFERENCES `roles` (`id`) ON DELETE CASCADE ON UPDATE CASCADE,
    CONSTRAINT `fk_role_permissions_permission` FOREIGN KEY (`permission_id`) REFERENCES `permissions` (`id`) ON DELETE CASCADE ON UPDATE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ----------------------------------------------------------------------------
-- 5. session_policies (Entidad: com.exportrace.entity.SessionPolicy)
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `session_policies` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `absolute_timeout_minutes` INT NOT NULL,
    `enabled` TINYINT(1) NOT NULL DEFAULT 1,
    `idle_timeout_minutes` INT NOT NULL,
    `role` VARCHAR(50) NOT NULL,
    `updated_at` DATETIME(6) DEFAULT NULL,
    `updated_by` VARCHAR(255) DEFAULT NULL,
    `warning_before_minutes` INT NOT NULL,
    PRIMARY KEY (`id`),
    CONSTRAINT `uk_session_policies_role` UNIQUE (`role`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ----------------------------------------------------------------------------
-- 6. products (Entidad: com.exportrace.entity.Product)
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `products` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `activo` TINYINT(1) DEFAULT 1,
    `codigo` VARCHAR(255) NOT NULL,
    `descripcion` VARCHAR(255) DEFAULT NULL,
    `especie` VARCHAR(255) DEFAULT NULL,
    `nombre` VARCHAR(255) NOT NULL,
    `nombre_cientifico` VARCHAR(255) DEFAULT NULL,
    `tipo_procesamiento` VARCHAR(255) DEFAULT NULL,
    `unidad_medida` VARCHAR(255) DEFAULT NULL,
    `temp_critica_max` DOUBLE DEFAULT -15.0,
    `temp_optima_max` DOUBLE DEFAULT -18.0,
    `temp_optima_min` DOUBLE DEFAULT -25.0,
    `temp_warning_max` DOUBLE DEFAULT -15.0,
    `tipo_conservacion` VARCHAR(255) DEFAULT 'CONGELADO',
    PRIMARY KEY (`id`),
    CONSTRAINT `uk_products_codigo` UNIQUE (`codigo`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ----------------------------------------------------------------------------
-- 7. users (Entidad: com.exportrace.entity.User)
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `users` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `activo` TINYINT(1) DEFAULT 1,
    `apellido` VARCHAR(255) DEFAULT NULL,
    `area` VARCHAR(255) DEFAULT NULL,
    `email` VARCHAR(255) NOT NULL,
    `fecha_creacion` DATETIME(6) DEFAULT NULL,
    `nombre` VARCHAR(255) NOT NULL,
    `password_hash` VARCHAR(255) NOT NULL,
    `ultimo_acceso` DATETIME(6) DEFAULT NULL,
    `role_id` BIGINT NOT NULL,
    PRIMARY KEY (`id`),
    CONSTRAINT `uk_users_email` UNIQUE (`email`),
    KEY `idx_users_role_id` (`role_id`),
    CONSTRAINT `fk_users_role` FOREIGN KEY (`role_id`) REFERENCES `roles` (`id`) ON DELETE RESTRICT ON UPDATE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ----------------------------------------------------------------------------
-- 8. user_module_access (Entidad: com.exportrace.entity.UserModuleAccess)
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `user_module_access` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `activo` TINYINT(1) DEFAULT 1,
    `created_at` DATETIME(6) NOT NULL,
    `granted_by` VARCHAR(255) DEFAULT NULL,
    `module_id` BIGINT NOT NULL,
    `user_id` BIGINT NOT NULL,
    PRIMARY KEY (`id`),
    CONSTRAINT `uk_user_module_access_user_module` UNIQUE (`user_id`, `module_id`),
    KEY `idx_user_module_access_module_id` (`module_id`),
    CONSTRAINT `fk_user_module_access_user` FOREIGN KEY (`user_id`) REFERENCES `users` (`id`) ON DELETE CASCADE ON UPDATE CASCADE,
    CONSTRAINT `fk_user_module_access_module` FOREIGN KEY (`module_id`) REFERENCES `modules` (`id`) ON DELETE CASCADE ON UPDATE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ----------------------------------------------------------------------------
-- 9. user_sessions (Entidad: com.exportrace.entity.UserSession)
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `user_sessions` (
    `id` VARCHAR(64) NOT NULL,
    `created_at` DATETIME(6) NOT NULL,
    `expires_at` DATETIME(6) NOT NULL,
    `ip_address` VARCHAR(255) DEFAULT NULL,
    `last_activity_at` DATETIME(6) NOT NULL,
    `refresh_token_hash` VARCHAR(128) NOT NULL,
    `revocation_reason` VARCHAR(255) DEFAULT NULL,
    `revoked_at` DATETIME(6) DEFAULT NULL,
    `status` VARCHAR(20) NOT NULL,
    `user_agent` VARCHAR(500) DEFAULT NULL,
    `user_id` BIGINT NOT NULL,
    PRIMARY KEY (`id`),
    KEY `idx_user_sessions_user_id` (`user_id`),
    KEY `idx_user_sessions_refresh_token` (`refresh_token_hash`),
    KEY `idx_user_sessions_status` (`status`),
    CONSTRAINT `fk_user_sessions_user` FOREIGN KEY (`user_id`) REFERENCES `users` (`id`) ON DELETE CASCADE ON UPDATE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ----------------------------------------------------------------------------
-- 10. lots (Entidad: com.exportrace.entity.Lot)
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `lots` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `cantidad_empaques` INT DEFAULT NULL,
    `codigo` VARCHAR(255) NOT NULL,
    `embarcacion` VARCHAR(255) DEFAULT NULL,
    `estado` VARCHAR(255) NOT NULL,
    `fecha_actualizacion` DATETIME(6) DEFAULT NULL,
    `fecha_creacion` DATETIME(6) NOT NULL,
    `fecha_produccion` DATE DEFAULT NULL,
    `fecha_vencimiento` DATE DEFAULT NULL,
    `inspeccionado_por` VARCHAR(255) DEFAULT NULL,
    `linea_procesamiento` VARCHAR(255) DEFAULT NULL,
    `observaciones` TEXT DEFAULT NULL,
    `peso_neto_kg` DOUBLE DEFAULT NULL,
    `planta_procesamiento` VARCHAR(255) DEFAULT NULL,
    `proveedor` VARCHAR(255) DEFAULT NULL,
    `qr_token` VARCHAR(255) NOT NULL,
    `tipo_empaque` VARCHAR(255) DEFAULT NULL,
    `producto_id` BIGINT DEFAULT NULL,
    `version` BIGINT DEFAULT 0,
    PRIMARY KEY (`id`),
    CONSTRAINT `uk_lots_codigo` UNIQUE (`codigo`),
    CONSTRAINT `uk_lots_qr_token` UNIQUE (`qr_token`),
    KEY `idx_lots_producto_id` (`producto_id`),
    KEY `idx_lots_estado` (`estado`),
    CONSTRAINT `fk_lots_producto` FOREIGN KEY (`producto_id`) REFERENCES `products` (`id`) ON DELETE SET NULL ON UPDATE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ----------------------------------------------------------------------------
-- 11. lot_histories (Entidad: com.exportrace.entity.LotHistory)
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `lot_histories` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `comentario` TEXT DEFAULT NULL,
    `estado_anterior` VARCHAR(255) DEFAULT NULL,
    `estado_nuevo` VARCHAR(255) NOT NULL,
    `fecha_cambio` DATETIME(6) NOT NULL,
    `usuario_nombre` VARCHAR(255) DEFAULT NULL,
    `usuario_rol` VARCHAR(255) DEFAULT NULL,
    `lote_id` BIGINT NOT NULL,
    PRIMARY KEY (`id`),
    KEY `idx_lot_histories_lote_id` (`lote_id`),
    CONSTRAINT `fk_lot_histories_lote` FOREIGN KEY (`lote_id`) REFERENCES `lots` (`id`) ON DELETE CASCADE ON UPDATE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ----------------------------------------------------------------------------
-- 12. quality_inspections (Entidad: com.exportrace.entity.QualityInspection)
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `quality_inspections` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `lote_id` BIGINT NOT NULL,
    `numero_inspeccion` INT NOT NULL DEFAULT 1,
    `inspector_nombre` VARCHAR(255) DEFAULT NULL,
    `fecha_inspeccion` DATETIME(6) DEFAULT NULL,
    `apariencia` VARCHAR(255) DEFAULT NULL,
    `evaluacion_color` VARCHAR(255) DEFAULT NULL,
    `textura` VARCHAR(255) DEFAULT NULL,
    `olor` VARCHAR(255) DEFAULT NULL,
    `examen_parasitologico` VARCHAR(255) DEFAULT NULL,
    `resultado_organoleptico` VARCHAR(255) DEFAULT NULL,
    `observaciones` TEXT DEFAULT NULL,
    `motivo_reinspeccion` TEXT DEFAULT NULL,
    `evidencia_fotos_url` TEXT DEFAULT NULL,
    `fecha_creacion` DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    `creado_por` VARCHAR(150) DEFAULT NULL,
    PRIMARY KEY (`id`),
    CONSTRAINT `uk_lote_numero_inspeccion` UNIQUE (`lote_id`, `numero_inspeccion`),
    CONSTRAINT `fk_quality_inspections_lote` FOREIGN KEY (`lote_id`) REFERENCES `lots` (`id`) ON DELETE CASCADE ON UPDATE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ----------------------------------------------------------------------------
-- 13. qa_evidences (Entidad: com.exportrace.entity.QaEvidence)
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `qa_evidences` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `description` TEXT DEFAULT NULL,
    `file_name` VARCHAR(255) DEFAULT NULL,
    `file_size` BIGINT NOT NULL,
    `file_url` VARCHAR(255) DEFAULT NULL,
    `mime_type` VARCHAR(255) NOT NULL,
    `uploaded_at` DATETIME(6) NOT NULL,
    `uploaded_by` VARCHAR(255) NOT NULL,
    `inspection_id` BIGINT NOT NULL,
    `lot_id` BIGINT NOT NULL,
    `active` TINYINT(1) NOT NULL DEFAULT 1,
    `original_file_name` VARCHAR(255) NOT NULL,
    `sha256` VARCHAR(64) DEFAULT NULL,
    `storage_path` VARCHAR(500) NOT NULL,
    `stored_file_name` VARCHAR(255) NOT NULL,
    PRIMARY KEY (`id`),
    KEY `idx_qa_evidences_inspection_id` (`inspection_id`),
    KEY `idx_qa_evidences_lot_id` (`lot_id`),
    CONSTRAINT `fk_qa_evidences_inspection` FOREIGN KEY (`inspection_id`) REFERENCES `quality_inspections` (`id`) ON DELETE CASCADE ON UPDATE CASCADE,
    CONSTRAINT `fk_qa_evidences_lot` FOREIGN KEY (`lot_id`) REFERENCES `lots` (`id`) ON DELETE CASCADE ON UPDATE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ----------------------------------------------------------------------------
-- 14. cold_chain_records (Entidad: com.exportrace.entity.ColdChainRecord)
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `cold_chain_records` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `estado_medicion` VARCHAR(255) NOT NULL,
    `fecha_hora` DATETIME(6) NOT NULL,
    `observaciones` TEXT DEFAULT NULL,
    `responsable_nombre` VARCHAR(255) DEFAULT NULL,
    `temperatura_celsius` DOUBLE NOT NULL,
    `ubicacion_camara` VARCHAR(255) DEFAULT NULL,
    `lote_id` BIGINT NOT NULL,
    PRIMARY KEY (`id`),
    KEY `idx_cold_chain_records_lote_id` (`lote_id`),
    CONSTRAINT `fk_cold_chain_records_lote` FOREIGN KEY (`lote_id`) REFERENCES `lots` (`id`) ON DELETE CASCADE ON UPDATE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ----------------------------------------------------------------------------
-- 15. cold_chain_incidents (Entidad: com.exportrace.entity.ColdChainIncident)
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `cold_chain_incidents` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `acciones_tomadas` TEXT DEFAULT NULL,
    `estado` VARCHAR(255) NOT NULL,
    `evidencia_url` VARCHAR(255) DEFAULT NULL,
    `fecha_creacion` DATETIME(6) NOT NULL,
    `fecha_resolucion` DATETIME(6) DEFAULT NULL,
    `fecha_revision` DATETIME(6) DEFAULT NULL,
    `justificacion_tecnica` TEXT DEFAULT NULL,
    `observaciones` TEXT DEFAULT NULL,
    `resuelto_por` VARCHAR(255) DEFAULT NULL,
    `revisado_por` VARCHAR(255) DEFAULT NULL,
    `temperatura_leida` DOUBLE NOT NULL,
    `temperatura_limite` DOUBLE NOT NULL,
    `tipo_conservacion` VARCHAR(255) NOT NULL,
    `lote_id` BIGINT NOT NULL,
    `record_id` BIGINT DEFAULT NULL,
    PRIMARY KEY (`id`),
    KEY `idx_cold_chain_incidents_lote_id` (`lote_id`),
    KEY `idx_cold_chain_incidents_record_id` (`record_id`),
    CONSTRAINT `fk_cold_chain_incidents_lote` FOREIGN KEY (`lote_id`) REFERENCES `lots` (`id`) ON DELETE CASCADE ON UPDATE CASCADE,
    CONSTRAINT `fk_cold_chain_incidents_record` FOREIGN KEY (`record_id`) REFERENCES `cold_chain_records` (`id`) ON DELETE SET NULL ON UPDATE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ----------------------------------------------------------------------------
-- 16. documents (Entidad: com.exportrace.entity.Document)
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `documents` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `lote_id` BIGINT NOT NULL,
    `nombre` VARCHAR(255) NOT NULL,
    `tipo` VARCHAR(255) NOT NULL,
    `url` VARCHAR(500) NOT NULL,
    `fecha_subida` DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    `subido_por` VARCHAR(255) DEFAULT NULL,
    `version` INT NOT NULL DEFAULT 1,
    `sha256` VARCHAR(64) DEFAULT NULL,
    `mime_type` VARCHAR(255) DEFAULT 'application/pdf',
    `file_size` BIGINT DEFAULT 0,
    `active` TINYINT(1) NOT NULL DEFAULT 1,
    `file_path` VARCHAR(500) DEFAULT NULL,
    PRIMARY KEY (`id`),
    CONSTRAINT `uk_lot_doc_type_version` UNIQUE (`lote_id`, `tipo`, `version`),
    CONSTRAINT `fk_documents_lote` FOREIGN KEY (`lote_id`) REFERENCES `lots` (`id`) ON DELETE CASCADE ON UPDATE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ----------------------------------------------------------------------------
-- 17. sanitary_certifications (Entidad: com.exportrace.entity.SanitaryCertification)
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `sanitary_certifications` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `entidad_emisora` VARCHAR(255) DEFAULT 'SANIPES',
    `estado` VARCHAR(255) NOT NULL,
    `fecha_emision` DATETIME(6) DEFAULT NULL,
    `fecha_solicitud` DATETIME(6) DEFAULT NULL,
    `fecha_vencimiento` DATETIME(6) DEFAULT NULL,
    `numero_certificado` VARCHAR(255) DEFAULT NULL,
    `observaciones` TEXT DEFAULT NULL,
    `pdf_url` VARCHAR(255) DEFAULT NULL,
    `lote_id` BIGINT NOT NULL,
    PRIMARY KEY (`id`),
    CONSTRAINT `uk_sanitary_certifications_lote_id` UNIQUE (`lote_id`),
    CONSTRAINT `fk_sanitary_certifications_lote` FOREIGN KEY (`lote_id`) REFERENCES `lots` (`id`) ON DELETE CASCADE ON UPDATE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ----------------------------------------------------------------------------
-- 18. dispatches (Entidad: com.exportrace.entity.Dispatch)
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `dispatches` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `duas_exportacion` VARCHAR(255) DEFAULT NULL,
    `estado` VARCHAR(255) NOT NULL,
    `fecha_despacho` DATETIME(6) DEFAULT NULL,
    `fecha_estimada_llegada` DATETIME(6) DEFAULT NULL,
    `guia_remision` VARCHAR(255) DEFAULT NULL,
    `numero_contenedor` VARCHAR(255) DEFAULT NULL,
    `observaciones` TEXT DEFAULT NULL,
    `placa_vehiculo` VARCHAR(255) DEFAULT NULL,
    `precinto_seguridad` VARCHAR(255) DEFAULT NULL,
    `puerto_destino` VARCHAR(255) DEFAULT NULL,
    `puerto_origen` VARCHAR(255) DEFAULT NULL,
    `transportista` VARCHAR(255) DEFAULT NULL,
    `lote_id` BIGINT NOT NULL,
    PRIMARY KEY (`id`),
    CONSTRAINT `uk_dispatches_lote_id` UNIQUE (`lote_id`),
    CONSTRAINT `fk_dispatches_lote` FOREIGN KEY (`lote_id`) REFERENCES `lots` (`id`) ON DELETE CASCADE ON UPDATE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ----------------------------------------------------------------------------
-- 19. notifications (Entidad: com.exportrace.entity.Notification)
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `notifications` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `created_at` DATETIME(6) NOT NULL,
    `entity_id` VARCHAR(255) DEFAULT NULL,
    `entity_type` VARCHAR(255) DEFAULT NULL,
    `is_read` TINYINT(1) NOT NULL DEFAULT 0,
    `message` TEXT NOT NULL,
    `module` VARCHAR(255) NOT NULL,
    `priority` VARCHAR(255) NOT NULL,
    `read_at` DATETIME(6) DEFAULT NULL,
    `route` VARCHAR(255) DEFAULT NULL,
    `target_role` VARCHAR(255) DEFAULT NULL,
    `title` VARCHAR(255) NOT NULL,
    `type` VARCHAR(255) NOT NULL,
    `user_id` BIGINT DEFAULT NULL,
    PRIMARY KEY (`id`),
    KEY `idx_notifications_user_id` (`user_id`),
    KEY `idx_notifications_target_role` (`target_role`),
    KEY `idx_notifications_created_at` (`created_at`),
    CONSTRAINT `fk_notifications_user` FOREIGN KEY (`user_id`) REFERENCES `users` (`id`) ON DELETE SET NULL ON UPDATE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ----------------------------------------------------------------------------
-- 20. incident_reports (Entidad: com.exportrace.entity.IncidentReport)
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `incident_reports` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `assigned_agent_name` VARCHAR(150) DEFAULT NULL,
    `category` VARCHAR(40) NOT NULL,
    `closed_at` DATETIME(6) DEFAULT NULL,
    `code` VARCHAR(30) NOT NULL,
    `correlation_id` VARCHAR(64) NOT NULL,
    `created_at` DATETIME(6) NOT NULL,
    `description` TEXT NOT NULL,
    `first_response_at` DATETIME(6) DEFAULT NULL,
    `impact` VARCHAR(20) NOT NULL,
    `jira_issue_key` VARCHAR(50) DEFAULT NULL,
    `jira_last_sync_at` DATETIME(6) DEFAULT NULL,
    `jira_request_id` VARCHAR(50) DEFAULT NULL,
    `last_sync_error` TEXT DEFAULT NULL,
    `module` VARCHAR(60) DEFAULT NULL,
    `priority` VARCHAR(20) NOT NULL,
    `reporter_email` VARCHAR(150) NOT NULL,
    `reporter_role` VARCHAR(50) NOT NULL,
    `reporter_username` VARCHAR(150) NOT NULL,
    `resolution_summary` TEXT DEFAULT NULL,
    `resolved_at` DATETIME(6) DEFAULT NULL,
    `route` VARCHAR(255) DEFAULT NULL,
    `sla_breached` TINYINT(1) NOT NULL DEFAULT 0,
    `sla_first_response_target_at` DATETIME(6) DEFAULT NULL,
    `sla_resolution_target_at` DATETIME(6) DEFAULT NULL,
    `status` VARCHAR(30) NOT NULL DEFAULT 'REPORTED',
    `summary` VARCHAR(200) NOT NULL,
    `sync_attempts` INT NOT NULL DEFAULT 0,
    `sync_status` VARCHAR(30) NOT NULL DEFAULT 'PENDING',
    `updated_at` DATETIME(6) NOT NULL,
    `urgency` VARCHAR(20) NOT NULL,
    `version` BIGINT DEFAULT 0,
    `related_lot_id` BIGINT DEFAULT NULL,
    `reporter_user_id` BIGINT NOT NULL,
    `action_attempted` VARCHAR(200) DEFAULT NULL,
    `attachment_mime_type` VARCHAR(100) DEFAULT NULL,
    `attachment_original_name` VARCHAR(255) DEFAULT NULL,
    `attachment_sha256` VARCHAR(64) DEFAULT NULL,
    `attachment_size` BIGINT DEFAULT NULL,
    `attachment_stored_path` VARCHAR(500) DEFAULT NULL,
    `error_code` VARCHAR(80) DEFAULT NULL,
    `http_status` INT DEFAULT NULL,
    `jira_attachment_synced` TINYINT(1) DEFAULT 0,
    `lot_code_snapshot` VARCHAR(60) DEFAULT NULL,
    `sanitized_error_message` TEXT DEFAULT NULL,
    `source` VARCHAR(30) DEFAULT 'MANUAL_SUPPORT',
    `technical_request_id` VARCHAR(100) DEFAULT NULL,
    `work_continuity` VARCHAR(40) DEFAULT NULL,
    PRIMARY KEY (`id`),
    CONSTRAINT `uk_incident_code` UNIQUE (`code`),
    CONSTRAINT `uk_incident_correlation_id` UNIQUE (`correlation_id`),
    KEY `idx_incident_reporter_user` (`reporter_user_id`),
    KEY `idx_incident_status` (`status`),
    KEY `idx_incident_priority` (`priority`),
    KEY `idx_incident_sync_status` (`sync_status`),
    KEY `idx_incident_created_at` (`created_at`),
    KEY `idx_incident_related_lot` (`related_lot_id`),
    CONSTRAINT `fk_incident_reports_reporter` FOREIGN KEY (`reporter_user_id`) REFERENCES `users` (`id`) ON DELETE RESTRICT ON UPDATE CASCADE,
    CONSTRAINT `fk_incident_reports_lot` FOREIGN KEY (`related_lot_id`) REFERENCES `lots` (`id`) ON DELETE SET NULL ON UPDATE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ----------------------------------------------------------------------------
-- 21. service_requests (Entidad: com.exportrace.entity.ServiceRequest)
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `service_requests` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `code` VARCHAR(30) NOT NULL,
    `service_code` VARCHAR(30) NOT NULL,
    `service_title` VARCHAR(200) NOT NULL,
    `category_key` VARCHAR(40) NOT NULL,
    `category_label` VARCHAR(100) NOT NULL,
    `correlation_id` VARCHAR(64) NOT NULL,
    `requester_user_id` BIGINT NOT NULL,
    `requester_username` VARCHAR(150) NOT NULL,
    `requester_email` VARCHAR(150) NOT NULL,
    `requester_role` VARCHAR(50) NOT NULL,
    `summary` VARCHAR(200) NOT NULL,
    `lot_code` VARCHAR(60) NOT NULL DEFAULT '',
    `requested_information` TEXT NOT NULL,
    `additional_detail` TEXT DEFAULT NULL,
    `document_query_type` VARCHAR(120) DEFAULT NULL,
    `observed_field` VARCHAR(200) DEFAULT NULL,
    `problem_description` TEXT DEFAULT NULL,
    `field_to_correct` VARCHAR(200) DEFAULT NULL,
    `current_value` TEXT DEFAULT NULL,
    `proposed_value` TEXT DEFAULT NULL,
    `justification` TEXT DEFAULT NULL,
    `worker_name` VARCHAR(150) DEFAULT NULL,
    `affected_user` VARCHAR(150) DEFAULT NULL,
    `institutional_email` VARCHAR(150) DEFAULT NULL,
    `area` VARCHAR(100) DEFAULT NULL,
    `required_role` VARCHAR(100) DEFAULT NULL,
    `access_request_type` VARCHAR(100) DEFAULT NULL,
    `current_role_field` VARCHAR(100) DEFAULT NULL,
    `required_permissions` VARCHAR(150) DEFAULT NULL,
    `reason` TEXT DEFAULT NULL,
    `requires_approval` TINYINT(1) DEFAULT 0,
    `approval_status` VARCHAR(40) DEFAULT 'NOT_REQUIRED',
    `jira_status` VARCHAR(100) DEFAULT NULL,
    `jira_sla_summary` VARCHAR(255) DEFAULT NULL,
    `attachment_original_name` VARCHAR(255) DEFAULT NULL,
    `attachment_stored_path` VARCHAR(500) DEFAULT NULL,
    `attachment_mime_type` VARCHAR(100) DEFAULT NULL,
    `attachment_size` BIGINT DEFAULT NULL,
    `attachment_sha256` VARCHAR(64) DEFAULT NULL,
    `jira_attachment_synced` TINYINT(1) DEFAULT 0,
    `status` VARCHAR(30) NOT NULL DEFAULT 'REGISTERED',
    `created_at` DATETIME(6) NOT NULL,
    `updated_at` DATETIME(6) NOT NULL,
    `sla_target` VARCHAR(100) NOT NULL DEFAULT '4 horas hábiles',
    `sla_authority` VARCHAR(40) NOT NULL DEFAULT 'LOCAL_ESTIMATE',
    `jira_issue_key` VARCHAR(50) DEFAULT NULL,
    `jira_request_id` VARCHAR(50) DEFAULT NULL,
    `jira_request_type_id` VARCHAR(30) DEFAULT NULL,
    `jira_last_sync_at` DATETIME(6) DEFAULT NULL,
    `sync_status` VARCHAR(30) NOT NULL DEFAULT 'PENDING',
    `sync_attempts` INT NOT NULL DEFAULT 0,
    `last_sync_error` TEXT DEFAULT NULL,
    `version` BIGINT DEFAULT 0,
    PRIMARY KEY (`id`),
    CONSTRAINT `uk_service_request_code` UNIQUE (`code`),
    CONSTRAINT `uk_service_request_correlation_id` UNIQUE (`correlation_id`),
    KEY `idx_sr_requester_user` (`requester_user_id`),
    KEY `idx_sr_service_code` (`service_code`),
    KEY `idx_sr_status` (`status`),
    KEY `idx_sr_sync_status` (`sync_status`),
    KEY `idx_sr_created_at` (`created_at`),
    CONSTRAINT `fk_service_requests_requester` FOREIGN KEY (`requester_user_id`) REFERENCES `users` (`id`) ON DELETE RESTRICT ON UPDATE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ----------------------------------------------------------------------------
-- 22. service_request_comments (Entidad: com.exportrace.entity.ServiceRequestComment)
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `service_request_comments` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `author_display_name` VARCHAR(150) NOT NULL,
    `body` TEXT NOT NULL,
    `created_at` DATETIME(6) NOT NULL,
    `jira_comment_id` VARCHAR(64) DEFAULT NULL,
    `public_comment` TINYINT(1) NOT NULL DEFAULT 1,
    `service_request_id` BIGINT NOT NULL,
    `source` VARCHAR(30) NOT NULL DEFAULT 'JIRA',
    PRIMARY KEY (`id`),
    CONSTRAINT `uk_sr_comment_jira_id` UNIQUE (`jira_comment_id`),
    KEY `idx_sr_comment_request_id` (`service_request_id`),
    KEY `idx_sr_comment_created_at` (`created_at`),
    CONSTRAINT `fk_sr_comments_request` FOREIGN KEY (`service_request_id`) REFERENCES `service_requests` (`id`) ON DELETE CASCADE ON UPDATE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ----------------------------------------------------------------------------
-- 23. audit_logs (Entidad: com.exportrace.entity.AuditLog)
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `audit_logs` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `action` VARCHAR(255) NOT NULL,
    `created_at` DATETIME(6) NOT NULL,
    `description` VARCHAR(2000) DEFAULT NULL,
    `entity_id` VARCHAR(255) DEFAULT NULL,
    `entity_type` VARCHAR(255) DEFAULT NULL,
    `ip_address` VARCHAR(255) DEFAULT NULL,
    `module` VARCHAR(255) NOT NULL,
    `new_value` TEXT DEFAULT NULL,
    `previous_value` TEXT DEFAULT NULL,
    `result` VARCHAR(255) NOT NULL,
    `user_agent` VARCHAR(255) DEFAULT NULL,
    `user_id` BIGINT DEFAULT NULL,
    `user_role` VARCHAR(255) DEFAULT NULL,
    `username_snapshot` VARCHAR(255) NOT NULL,
    PRIMARY KEY (`id`),
    KEY `idx_audit_logs_user_id` (`user_id`),
    KEY `idx_audit_logs_action` (`action`),
    KEY `idx_audit_logs_created_at` (`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

SET FOREIGN_KEY_CHECKS = 1;
