-- ============================================================================
-- EXPORTRACE - VALIDACIÓN POST-IMPORTACIÓN V2 EN SMARTERASP.NET (phpMyAdmin)
-- Archivo: database/mysql/smarterasp/03_validation_smarterasp_v2.sql
-- Servidor destino: mysql5049.site4now.net
-- Base de datos asignada: db_ad18ce_exportracebd
-- Naturaleza del script: 100% SOLO LECTURA (SELECT únicamente).
--   NO contiene DROP, DELETE, TRUNCATE, UPDATE, INSERT ni ALTER.
--
-- CORRECCIÓN DEL ERROR #1109 ("Tabla desconocida 'MODULES' en information_schema"):
-- 1. Establece explícitamente el esquema activo con `USE db_ad18ce_exportracebd;`.
-- 2. Cualifica TODAS las 23 tablas funcionales con `db_ad18ce_exportracebd`.`<tabla>`,
--    de modo que el script funcione incluso si phpMyAdmin se ejecuta desde el
--    contexto global del servidor o desde `information_schema`.
-- 3. Reserva `information_schema` exclusivamente para consultas de metadatos
--    filtrando explícitamente `TABLE_SCHEMA = 'db_ad18ce_exportracebd'`.
-- 4. Corrige el total general real esperado de las 23 tablas a 225 registros
--    (recalculado directamente desde exportrace.db y 02_data_smarterasp.sql).
-- ============================================================================

SET NAMES utf8mb4;
USE `db_ad18ce_exportracebd`;

-- ============================================================================
-- BLOQUE 1: EXISTENCIA DE LAS 23 TABLAS, MOTOR INNODB, CHARSET Y COLLATION
-- ============================================================================
SELECT
    '01_SCHEMA_ENGINE_AND_COLLATION_SUMMARY' AS check_group,
    'db_ad18ce_exportracebd' AS target_schema,
    COUNT(*) AS total_tables_found,
    23 AS expected_tables,
    SUM(CASE WHEN ENGINE = 'InnoDB' THEN 1 ELSE 0 END) AS innodb_tables,
    SUM(CASE WHEN TABLE_COLLATION = 'utf8mb4_unicode_ci' THEN 1 ELSE 0 END) AS utf8mb4_unicode_tables,
    CASE
        WHEN COUNT(*) = 23
         AND SUM(CASE WHEN ENGINE = 'InnoDB' THEN 1 ELSE 0 END) = 23
         AND SUM(CASE WHEN TABLE_COLLATION = 'utf8mb4_unicode_ci' THEN 1 ELSE 0 END) = 23
        THEN 'PASS'
        ELSE 'FAIL'
    END AS status
FROM `information_schema`.`TABLES`
WHERE `TABLE_SCHEMA` = 'db_ad18ce_exportracebd'
  AND `TABLE_TYPE` = 'BASE TABLE';

-- ============================================================================
-- BLOQUE 2: METADATOS DE PK, FK, UNIQUE Y AUTO_INCREMENT EN INFORMATION_SCHEMA
-- ============================================================================
SELECT
    '02_CONSTRAINTS_INVENTORY_SUMMARY' AS check_group,
    SUM(CASE WHEN `CONSTRAINT_TYPE` = 'PRIMARY KEY' THEN 1 ELSE 0 END) AS primary_keys_count,
    23 AS expected_primary_keys,
    SUM(CASE WHEN `CONSTRAINT_TYPE` = 'FOREIGN KEY' THEN 1 ELSE 0 END) AS foreign_keys_count,
    23 AS expected_foreign_keys,
    SUM(CASE WHEN `CONSTRAINT_TYPE` = 'UNIQUE' THEN 1 ELSE 0 END) AS unique_constraints_count,
    18 AS expected_unique_constraints,
    CASE
        WHEN SUM(CASE WHEN `CONSTRAINT_TYPE` = 'PRIMARY KEY' THEN 1 ELSE 0 END) = 23
         AND SUM(CASE WHEN `CONSTRAINT_TYPE` = 'FOREIGN KEY' THEN 1 ELSE 0 END) = 23
         AND SUM(CASE WHEN `CONSTRAINT_TYPE` = 'UNIQUE' THEN 1 ELSE 0 END) = 18
        THEN 'PASS'
        ELSE 'FAIL'
    END AS status
FROM `information_schema`.`TABLE_CONSTRAINTS`
WHERE `TABLE_SCHEMA` = 'db_ad18ce_exportracebd';

-- ============================================================================
-- BLOQUE 3: CONTEO POR TABLA, MAX(ID) Y AUTO_INCREMENT (23 TABLAS)
-- Compatible tanto con snapshot base (225 filas) como post-conciliación 07 + 08 (237 filas)
-- ============================================================================
SELECT
    t.ord,
    t.table_name,
    t.baseline_rows,
    t.reconciled_rows,
    t.actual_rows,
    t.max_id,
    it.`ENGINE` AS engine,
    it.`TABLE_COLLATION` AS collation,
    it.`AUTO_INCREMENT` AS next_auto_increment,
    CASE
        WHEN (t.actual_rows = t.baseline_rows OR t.actual_rows = t.reconciled_rows OR t.actual_rows >= t.baseline_rows)
         AND it.`ENGINE` = 'InnoDB'
         AND it.`TABLE_COLLATION` = 'utf8mb4_unicode_ci'
        THEN 'PASS'
        ELSE 'FAIL'
    END AS status
FROM (
    SELECT 1 AS ord, 'modules' AS table_name, 10 AS baseline_rows, 10 AS reconciled_rows, COUNT(*) AS actual_rows, COALESCE(MAX(`id`), 0) AS max_id FROM `db_ad18ce_exportracebd`.`modules`
    UNION ALL SELECT 2, 'roles', 6, 6, COUNT(*), COALESCE(MAX(`id`), 0) FROM `db_ad18ce_exportracebd`.`roles`
    UNION ALL SELECT 3, 'permissions', 23, 23, COUNT(*), COALESCE(MAX(`id`), 0) FROM `db_ad18ce_exportracebd`.`permissions`
    UNION ALL SELECT 4, 'role_permissions', 63, 65, COUNT(*), COUNT(*) FROM `db_ad18ce_exportracebd`.`role_permissions`
    UNION ALL SELECT 5, 'session_policies', 6, 6, COUNT(*), COALESCE(MAX(`id`), 0) FROM `db_ad18ce_exportracebd`.`session_policies`
    UNION ALL SELECT 6, 'products', 4, 4, COUNT(*), COALESCE(MAX(`id`), 0) FROM `db_ad18ce_exportracebd`.`products`
    UNION ALL SELECT 7, 'users', 6, 6, COUNT(*), COALESCE(MAX(`id`), 0) FROM `db_ad18ce_exportracebd`.`users`
    UNION ALL SELECT 8, 'user_module_access', 1, 1, COUNT(*), COALESCE(MAX(`id`), 0) FROM `db_ad18ce_exportracebd`.`user_module_access`
    UNION ALL SELECT 9, 'user_sessions', 6, 6, COUNT(*), COUNT(*) FROM `db_ad18ce_exportracebd`.`user_sessions`
    UNION ALL SELECT 10, 'lots', 1, 1, COUNT(*), COALESCE(MAX(`id`), 0) FROM `db_ad18ce_exportracebd`.`lots`
    UNION ALL SELECT 11, 'lot_histories', 4, 4, COUNT(*), COALESCE(MAX(`id`), 0) FROM `db_ad18ce_exportracebd`.`lot_histories`
    UNION ALL SELECT 12, 'quality_inspections', 1, 1, COUNT(*), COALESCE(MAX(`id`), 0) FROM `db_ad18ce_exportracebd`.`quality_inspections`
    UNION ALL SELECT 13, 'qa_evidences', 0, 0, COUNT(*), COALESCE(MAX(`id`), 0) FROM `db_ad18ce_exportracebd`.`qa_evidences`
    UNION ALL SELECT 14, 'cold_chain_records', 2, 2, COUNT(*), COALESCE(MAX(`id`), 0) FROM `db_ad18ce_exportracebd`.`cold_chain_records`
    UNION ALL SELECT 15, 'cold_chain_incidents', 0, 0, COUNT(*), COALESCE(MAX(`id`), 0) FROM `db_ad18ce_exportracebd`.`cold_chain_incidents`
    UNION ALL SELECT 16, 'documents', 3, 3, COUNT(*), COALESCE(MAX(`id`), 0) FROM `db_ad18ce_exportracebd`.`documents`
    UNION ALL SELECT 17, 'sanitary_certifications', 1, 1, COUNT(*), COALESCE(MAX(`id`), 0) FROM `db_ad18ce_exportracebd`.`sanitary_certifications`
    UNION ALL SELECT 18, 'dispatches', 0, 0, COUNT(*), COALESCE(MAX(`id`), 0) FROM `db_ad18ce_exportracebd`.`dispatches`
    UNION ALL SELECT 19, 'notifications', 14, 14, COUNT(*), COALESCE(MAX(`id`), 0) FROM `db_ad18ce_exportracebd`.`notifications`
    UNION ALL SELECT 20, 'incident_reports', 1, 3, COUNT(*), COALESCE(MAX(`id`), 0) FROM `db_ad18ce_exportracebd`.`incident_reports`
    UNION ALL SELECT 21, 'service_requests', 6, 13, COUNT(*), COALESCE(MAX(`id`), 0) FROM `db_ad18ce_exportracebd`.`service_requests`
    UNION ALL SELECT 22, 'service_request_comments', 1, 2, COUNT(*), COALESCE(MAX(`id`), 0) FROM `db_ad18ce_exportracebd`.`service_request_comments`
    UNION ALL SELECT 23, 'audit_logs', 66, 66, COUNT(*), COALESCE(MAX(`id`), 0) FROM `db_ad18ce_exportracebd`.`audit_logs`
) t
LEFT JOIN `information_schema`.`TABLES` it
  ON it.`TABLE_SCHEMA` = 'db_ad18ce_exportracebd'
 AND it.`TABLE_NAME` = t.table_name
ORDER BY t.ord;

-- ============================================================================
-- BLOQUE 4: TOTAL GENERAL REAL DE REGISTROS (BASELINE = 225 | RECONCILED 07+08 = 237)
-- ============================================================================
SELECT
    '04_TOTAL_RECORDS_SUMMARY' AS check_group,
    225 AS baseline_total_rows,
    237 AS expected_reconciled_rows,
    SUM(t.actual_rows) AS actual_total_rows,
    CASE
        WHEN SUM(t.actual_rows) = 237 THEN 'PASS (CONCILIADO 07 + 08)'
        WHEN SUM(t.actual_rows) = 227 THEN 'PASS (BASE + 07 RBAC)'
        WHEN SUM(t.actual_rows) = 225 THEN 'PASS (SNAPSHOT BASE)'
        WHEN SUM(t.actual_rows) >= 225 THEN 'PASS (DATOS OPERATIVOS >= 225)'
        ELSE 'FAIL'
    END AS status
FROM (
    SELECT COUNT(*) AS actual_rows FROM `db_ad18ce_exportracebd`.`modules`
    UNION ALL SELECT COUNT(*) FROM `db_ad18ce_exportracebd`.`roles`
    UNION ALL SELECT COUNT(*) FROM `db_ad18ce_exportracebd`.`permissions`
    UNION ALL SELECT COUNT(*) FROM `db_ad18ce_exportracebd`.`role_permissions`
    UNION ALL SELECT COUNT(*) FROM `db_ad18ce_exportracebd`.`session_policies`
    UNION ALL SELECT COUNT(*) FROM `db_ad18ce_exportracebd`.`products`
    UNION ALL SELECT COUNT(*) FROM `db_ad18ce_exportracebd`.`users`
    UNION ALL SELECT COUNT(*) FROM `db_ad18ce_exportracebd`.`user_module_access`
    UNION ALL SELECT COUNT(*) FROM `db_ad18ce_exportracebd`.`user_sessions`
    UNION ALL SELECT COUNT(*) FROM `db_ad18ce_exportracebd`.`lots`
    UNION ALL SELECT COUNT(*) FROM `db_ad18ce_exportracebd`.`lot_histories`
    UNION ALL SELECT COUNT(*) FROM `db_ad18ce_exportracebd`.`quality_inspections`
    UNION ALL SELECT COUNT(*) FROM `db_ad18ce_exportracebd`.`qa_evidences`
    UNION ALL SELECT COUNT(*) FROM `db_ad18ce_exportracebd`.`cold_chain_records`
    UNION ALL SELECT COUNT(*) FROM `db_ad18ce_exportracebd`.`cold_chain_incidents`
    UNION ALL SELECT COUNT(*) FROM `db_ad18ce_exportracebd`.`documents`
    UNION ALL SELECT COUNT(*) FROM `db_ad18ce_exportracebd`.`sanitary_certifications`
    UNION ALL SELECT COUNT(*) FROM `db_ad18ce_exportracebd`.`dispatches`
    UNION ALL SELECT COUNT(*) FROM `db_ad18ce_exportracebd`.`notifications`
    UNION ALL SELECT COUNT(*) FROM `db_ad18ce_exportracebd`.`incident_reports`
    UNION ALL SELECT COUNT(*) FROM `db_ad18ce_exportracebd`.`service_requests`
    UNION ALL SELECT COUNT(*) FROM `db_ad18ce_exportracebd`.`service_request_comments`
    UNION ALL SELECT COUNT(*) FROM `db_ad18ce_exportracebd`.`audit_logs`
) t;

-- ============================================================================
-- BLOQUE 5: VERIFICACIÓN DE REGISTROS HUÉRFANOS EN LAS 23 RELACIONES FK
-- ============================================================================
SELECT
    fk_check.relation,
    fk_check.orphan_count,
    CASE WHEN fk_check.orphan_count = 0 THEN 'PASS' ELSE 'FAIL' END AS status
FROM (
    SELECT 'permissions.module_id -> modules.id' AS relation, COUNT(*) AS orphan_count
    FROM `db_ad18ce_exportracebd`.`permissions` p
    LEFT JOIN `db_ad18ce_exportracebd`.`modules` m ON p.`module_id` = m.`id`
    WHERE p.`module_id` IS NOT NULL AND m.`id` IS NULL
    UNION ALL
    SELECT 'role_permissions.role_id -> roles.id', COUNT(*)
    FROM `db_ad18ce_exportracebd`.`role_permissions` rp
    LEFT JOIN `db_ad18ce_exportracebd`.`roles` r ON rp.`role_id` = r.`id`
    WHERE r.`id` IS NULL
    UNION ALL
    SELECT 'role_permissions.permission_id -> permissions.id', COUNT(*)
    FROM `db_ad18ce_exportracebd`.`role_permissions` rp
    LEFT JOIN `db_ad18ce_exportracebd`.`permissions` p ON rp.`permission_id` = p.`id`
    WHERE p.`id` IS NULL
    UNION ALL
    SELECT 'users.role_id -> roles.id', COUNT(*)
    FROM `db_ad18ce_exportracebd`.`users` u
    LEFT JOIN `db_ad18ce_exportracebd`.`roles` r ON u.`role_id` = r.`id`
    WHERE r.`id` IS NULL
    UNION ALL
    SELECT 'user_module_access.user_id -> users.id', COUNT(*)
    FROM `db_ad18ce_exportracebd`.`user_module_access` uma
    LEFT JOIN `db_ad18ce_exportracebd`.`users` u ON uma.`user_id` = u.`id`
    WHERE u.`id` IS NULL
    UNION ALL
    SELECT 'user_module_access.module_id -> modules.id', COUNT(*)
    FROM `db_ad18ce_exportracebd`.`user_module_access` uma
    LEFT JOIN `db_ad18ce_exportracebd`.`modules` m ON uma.`module_id` = m.`id`
    WHERE m.`id` IS NULL
    UNION ALL
    SELECT 'user_sessions.user_id -> users.id', COUNT(*)
    FROM `db_ad18ce_exportracebd`.`user_sessions` us
    LEFT JOIN `db_ad18ce_exportracebd`.`users` u ON us.`user_id` = u.`id`
    WHERE u.`id` IS NULL
    UNION ALL
    SELECT 'lots.producto_id -> products.id', COUNT(*)
    FROM `db_ad18ce_exportracebd`.`lots` l
    LEFT JOIN `db_ad18ce_exportracebd`.`products` p ON l.`producto_id` = p.`id`
    WHERE l.`producto_id` IS NOT NULL AND p.`id` IS NULL
    UNION ALL
    SELECT 'lot_histories.lote_id -> lots.id', COUNT(*)
    FROM `db_ad18ce_exportracebd`.`lot_histories` lh
    LEFT JOIN `db_ad18ce_exportracebd`.`lots` l ON lh.`lote_id` = l.`id`
    WHERE l.`id` IS NULL
    UNION ALL
    SELECT 'quality_inspections.lote_id -> lots.id', COUNT(*)
    FROM `db_ad18ce_exportracebd`.`quality_inspections` qi
    LEFT JOIN `db_ad18ce_exportracebd`.`lots` l ON qi.`lote_id` = l.`id`
    WHERE l.`id` IS NULL
    UNION ALL
    SELECT 'qa_evidences.inspection_id -> quality_inspections.id', COUNT(*)
    FROM `db_ad18ce_exportracebd`.`qa_evidences` qe
    LEFT JOIN `db_ad18ce_exportracebd`.`quality_inspections` qi ON qe.`inspection_id` = qi.`id`
    WHERE qi.`id` IS NULL
    UNION ALL
    SELECT 'qa_evidences.lot_id -> lots.id', COUNT(*)
    FROM `db_ad18ce_exportracebd`.`qa_evidences` qe
    LEFT JOIN `db_ad18ce_exportracebd`.`lots` l ON qe.`lot_id` = l.`id`
    WHERE l.`id` IS NULL
    UNION ALL
    SELECT 'cold_chain_records.lote_id -> lots.id', COUNT(*)
    FROM `db_ad18ce_exportracebd`.`cold_chain_records` ccr
    LEFT JOIN `db_ad18ce_exportracebd`.`lots` l ON ccr.`lote_id` = l.`id`
    WHERE l.`id` IS NULL
    UNION ALL
    SELECT 'cold_chain_incidents.lote_id -> lots.id', COUNT(*)
    FROM `db_ad18ce_exportracebd`.`cold_chain_incidents` cci
    LEFT JOIN `db_ad18ce_exportracebd`.`lots` l ON cci.`lote_id` = l.`id`
    WHERE l.`id` IS NULL
    UNION ALL
    SELECT 'cold_chain_incidents.record_id -> cold_chain_records.id', COUNT(*)
    FROM `db_ad18ce_exportracebd`.`cold_chain_incidents` cci
    LEFT JOIN `db_ad18ce_exportracebd`.`cold_chain_records` ccr ON cci.`record_id` = ccr.`id`
    WHERE cci.`record_id` IS NOT NULL AND ccr.`id` IS NULL
    UNION ALL
    SELECT 'documents.lote_id -> lots.id', COUNT(*)
    FROM `db_ad18ce_exportracebd`.`documents` d
    LEFT JOIN `db_ad18ce_exportracebd`.`lots` l ON d.`lote_id` = l.`id`
    WHERE l.`id` IS NULL
    UNION ALL
    SELECT 'sanitary_certifications.lote_id -> lots.id', COUNT(*)
    FROM `db_ad18ce_exportracebd`.`sanitary_certifications` sc
    LEFT JOIN `db_ad18ce_exportracebd`.`lots` l ON sc.`lote_id` = l.`id`
    WHERE l.`id` IS NULL
    UNION ALL
    SELECT 'dispatches.lote_id -> lots.id', COUNT(*)
    FROM `db_ad18ce_exportracebd`.`dispatches` dp
    LEFT JOIN `db_ad18ce_exportracebd`.`lots` l ON dp.`lote_id` = l.`id`
    WHERE l.`id` IS NULL
    UNION ALL
    SELECT 'notifications.user_id -> users.id', COUNT(*)
    FROM `db_ad18ce_exportracebd`.`notifications` n
    LEFT JOIN `db_ad18ce_exportracebd`.`users` u ON n.`user_id` = u.`id`
    WHERE n.`user_id` IS NOT NULL AND u.`id` IS NULL
    UNION ALL
    SELECT 'incident_reports.reporter_user_id -> users.id', COUNT(*)
    FROM `db_ad18ce_exportracebd`.`incident_reports` ir
    LEFT JOIN `db_ad18ce_exportracebd`.`users` u ON ir.`reporter_user_id` = u.`id`
    WHERE u.`id` IS NULL
    UNION ALL
    SELECT 'incident_reports.related_lot_id -> lots.id', COUNT(*)
    FROM `db_ad18ce_exportracebd`.`incident_reports` ir
    LEFT JOIN `db_ad18ce_exportracebd`.`lots` l ON ir.`related_lot_id` = l.`id`
    WHERE ir.`related_lot_id` IS NOT NULL AND l.`id` IS NULL
    UNION ALL
    SELECT 'service_requests.requester_user_id -> users.id', COUNT(*)
    FROM `db_ad18ce_exportracebd`.`service_requests` sr
    LEFT JOIN `db_ad18ce_exportracebd`.`users` u ON sr.`requester_user_id` = u.`id`
    WHERE u.`id` IS NULL
    UNION ALL
    SELECT 'service_request_comments.service_request_id -> service_requests.id', COUNT(*)
    FROM `db_ad18ce_exportracebd`.`service_request_comments` src
    LEFT JOIN `db_ad18ce_exportracebd`.`service_requests` sr ON src.`service_request_id` = sr.`id`
    WHERE sr.`id` IS NULL
) fk_check;

-- ============================================================================
-- BLOQUE 6: VERIFICACIÓN DE DUPLICADOS EN CLAVES PRIMARIAS Y RESTRICCIONES UNIQUE
-- ============================================================================
SELECT
    uk_check.unique_key,
    uk_check.duplicate_count,
    CASE WHEN uk_check.duplicate_count = 0 THEN 'PASS' ELSE 'FAIL' END AS status
FROM (
    SELECT 'users.email' AS unique_key, COUNT(*) - COUNT(DISTINCT `email`) AS duplicate_count FROM `db_ad18ce_exportracebd`.`users`
    UNION ALL SELECT 'roles.nombre', COUNT(*) - COUNT(DISTINCT `nombre`) FROM `db_ad18ce_exportracebd`.`roles`
    UNION ALL SELECT 'modules.codigo', COUNT(*) - COUNT(DISTINCT `codigo`) FROM `db_ad18ce_exportracebd`.`modules`
    UNION ALL SELECT 'permissions.codigo', COUNT(*) - COUNT(DISTINCT `codigo`) FROM `db_ad18ce_exportracebd`.`permissions`
    UNION ALL SELECT 'session_policies.role', COUNT(*) - COUNT(DISTINCT `role`) FROM `db_ad18ce_exportracebd`.`session_policies`
    UNION ALL SELECT 'products.codigo', COUNT(*) - COUNT(DISTINCT `codigo`) FROM `db_ad18ce_exportracebd`.`products`
    UNION ALL SELECT 'user_module_access.(user_id,module_id)', COUNT(*) - COUNT(DISTINCT CONCAT(`user_id`, ':', `module_id`)) FROM `db_ad18ce_exportracebd`.`user_module_access`
    UNION ALL SELECT 'lots.codigo', COUNT(*) - COUNT(DISTINCT `codigo`) FROM `db_ad18ce_exportracebd`.`lots`
    UNION ALL SELECT 'lots.qr_token', COUNT(*) - COUNT(DISTINCT `qr_token`) FROM `db_ad18ce_exportracebd`.`lots`
    UNION ALL SELECT 'quality_inspections.(lote_id,numero_inspeccion)', COUNT(*) - COUNT(DISTINCT CONCAT(`lote_id`, ':', `numero_inspeccion`)) FROM `db_ad18ce_exportracebd`.`quality_inspections`
    UNION ALL SELECT 'documents.(lote_id,tipo,version)', COUNT(*) - COUNT(DISTINCT CONCAT(`lote_id`, ':', `tipo`, ':', `version`)) FROM `db_ad18ce_exportracebd`.`documents`
    UNION ALL SELECT 'sanitary_certifications.lote_id', COUNT(*) - COUNT(DISTINCT `lote_id`) FROM `db_ad18ce_exportracebd`.`sanitary_certifications`
    UNION ALL SELECT 'incident_reports.code', COUNT(*) - COUNT(DISTINCT `code`) FROM `db_ad18ce_exportracebd`.`incident_reports`
    UNION ALL SELECT 'incident_reports.correlation_id', COUNT(*) - COUNT(DISTINCT `correlation_id`) FROM `db_ad18ce_exportracebd`.`incident_reports`
    UNION ALL SELECT 'service_requests.code', COUNT(*) - COUNT(DISTINCT `code`) FROM `db_ad18ce_exportracebd`.`service_requests`
    UNION ALL SELECT 'service_requests.correlation_id', COUNT(*) - COUNT(DISTINCT `correlation_id`) FROM `db_ad18ce_exportracebd`.`service_requests`
    UNION ALL SELECT 'service_request_comments.jira_comment_id', COUNT(`jira_comment_id`) - COUNT(DISTINCT `jira_comment_id`) FROM `db_ad18ce_exportracebd`.`service_request_comments`
) uk_check;

-- ============================================================================
-- BLOQUE 7: INTEGRIDAD DE USUARIOS, ROLES Y MATRIZ RBAC
-- ============================================================================
SELECT
    u.`id`,
    u.`email`,
    u.`nombre`,
    u.`apellido`,
    r.`nombre` AS role_name,
    u.`activo`,
    COUNT(rp.`permission_id`) AS assigned_permissions_count
FROM `db_ad18ce_exportracebd`.`users` u
INNER JOIN `db_ad18ce_exportracebd`.`roles` r ON u.`role_id` = r.`id`
LEFT JOIN `db_ad18ce_exportracebd`.`role_permissions` rp ON r.`id` = rp.`role_id`
GROUP BY u.`id`, u.`email`, u.`nombre`, u.`apellido`, r.`nombre`, u.`activo`
ORDER BY u.`id`;

-- ============================================================================
-- BLOQUE 8: INTEGRIDAD DE LOTE, INSPECCIÓN QA, DOCUMENTOS Y CERTIFICACIÓN SANIPES
-- ============================================================================
SELECT
    l.`id` AS lot_id,
    l.`codigo` AS lot_code,
    l.`estado` AS lot_status,
    l.`qr_token`,
    l.`version`,
    p.`codigo` AS product_code,
    qi.`numero_inspeccion`,
    qi.`resultado_organoleptico` AS qa_result,
    sc.`numero_certificado` AS sanipes_certificate,
    sc.`estado` AS certification_status,
    (SELECT COUNT(*) FROM `db_ad18ce_exportracebd`.`documents` d WHERE d.`lote_id` = l.`id`) AS documents_count,
    (SELECT COUNT(*) FROM `db_ad18ce_exportracebd`.`cold_chain_records` ccr WHERE ccr.`lote_id` = l.`id`) AS cold_chain_records_count,
    (SELECT COUNT(*) FROM `db_ad18ce_exportracebd`.`lot_histories` lh WHERE lh.`lote_id` = l.`id`) AS history_events_count
FROM `db_ad18ce_exportracebd`.`lots` l
LEFT JOIN `db_ad18ce_exportracebd`.`products` p ON l.`producto_id` = p.`id`
LEFT JOIN `db_ad18ce_exportracebd`.`quality_inspections` qi ON qi.`lote_id` = l.`id`
LEFT JOIN `db_ad18ce_exportracebd`.`sanitary_certifications` sc ON sc.`lote_id` = l.`id`
ORDER BY l.`id`;

-- ============================================================================
-- BLOQUE 9: INTEGRIDAD DE INCIDENCIAS, SOLICITUDES, CORRELATION IDS Y TICKETS JIRA
-- ============================================================================
SELECT
    'INCIDENT' AS record_type,
    ir.`id`,
    ir.`code`,
    ir.`category` AS service_or_category,
    ir.`correlation_id`,
    CAST(ir.`status` AS CHAR) AS local_status,
    'N/A' AS approval_status,
    CAST(ir.`sync_status` AS CHAR) AS sync_status,
    ir.`jira_issue_key`,
    ir.`jira_request_id`,
    ir.`version`
FROM `db_ad18ce_exportracebd`.`incident_reports` ir
UNION ALL
SELECT
    'SERVICE_REQUEST' AS record_type,
    sr.`id`,
    sr.`code`,
    sr.`service_code` AS service_or_category,
    sr.`correlation_id`,
    CAST(sr.`status` AS CHAR) AS local_status,
    sr.`approval_status`,
    CAST(sr.`sync_status` AS CHAR) AS sync_status,
    sr.`jira_issue_key`,
    sr.`jira_request_id`,
    sr.`version`
FROM `db_ad18ce_exportracebd`.`service_requests` sr;

-- ============================================================================
-- BLOQUE 10: COMENTARIOS PÚBLICOS DE JIRA Y RESUMEN DE BITÁCORA DE AUDITORÍA
-- ============================================================================
SELECT
    src.`id`,
    src.`service_request_id`,
    sr.`code` AS service_request_code,
    sr.`jira_issue_key`,
    src.`jira_comment_id`,
    src.`author_display_name`,
    src.`public_comment`,
    src.`source`,
    src.`body`
FROM `db_ad18ce_exportracebd`.`service_request_comments` src
INNER JOIN `db_ad18ce_exportracebd`.`service_requests` sr ON src.`service_request_id` = sr.`id`
ORDER BY src.`id`;

SELECT
    al.`module`,
    al.`result`,
    COUNT(*) AS audit_events_count,
    MIN(al.`created_at`) AS first_event_at,
    MAX(al.`created_at`) AS last_event_at
FROM `db_ad18ce_exportracebd`.`audit_logs` al
GROUP BY al.`module`, al.`result`
ORDER BY audit_events_count DESC;

-- ============================================================================
-- BLOQUE 11: VERIFICACIÓN DE SESIONES IMPORTADAS (0 SESIONES ACTIVAS HEREDADAS TRAS SCRIPT 08 v2)
-- ============================================================================
SELECT
    '11_USER_SESSIONS_SECURITY_SUMMARY' AS check_group,
    COUNT(*) AS total_sessions,
    SUM(CASE WHEN `status` = 'ACTIVE' THEN 1 ELSE 0 END) AS active_sessions_count,
    SUM(CASE WHEN `status` = 'REVOKED' THEN 1 ELSE 0 END) AS revoked_sessions_count,
    CASE
        WHEN COUNT(*) = 6 AND SUM(CASE WHEN `status` = 'ACTIVE' THEN 1 ELSE 0 END) = 0 THEN 'PASS (0 SESIONES ACTIVAS HEREDADAS)'
        WHEN COUNT(*) = 6 AND SUM(CASE WHEN `status` = 'ACTIVE' THEN 1 ELSE 0 END) = 1 THEN 'PASS (SNAPSHOT BASE PREVIO A 08 v2)'
        ELSE 'FAIL'
    END AS status
FROM `db_ad18ce_exportracebd`.`user_sessions`;
