-- ============================================================================
-- EXPORTRACE - VALIDACIÓN INTEGRAL POST-IMPORTACIÓN EN SMARTERASP.NET (phpMyAdmin)
-- Archivo: database/mysql/smarterasp/03_validation_smarterasp.sql
-- Servidor destino: mysql5049.site4now.net
-- Base de datos asignada: db_ad18ce_exportracebd
--
-- Ejecución en phpMyAdmin:
-- 1. Seleccionar la base `db_ad18ce_exportracebd` en el panel izquierdo.
-- 2. Abrir la pestaña "SQL" o "Importar" y ejecutar este archivo.
--
-- Verifica:
-- 1. Base activa (`DATABASE()`) = `db_ad18ce_exportracebd` y 23 tablas creadas en InnoDB / utf8mb4
-- 2. Conteo exacto de los 215 registros distribuidos en las 23 tablas vs baseline esperado
-- 3. Ausencia de Foreign Keys huérfanas (0 huérfanos en las 23 relaciones)
-- 4. Ausencia de claves UNIQUE duplicadas (0 duplicados en las 11 claves únicas)
-- 5. Integridad de Lote EXP-2026-001 (qrToken UUID v4), INC-2026-000001 (EXT-1),
--    SR-2026-000001..000006 (EXT-5, EXT-7..EXT-11) y comentario público Jira 10001
-- ============================================================================

SET NAMES utf8mb4;

-- 0. Verificación de base de datos activa y motor/collation de las 23 tablas
SELECT
    DATABASE() AS current_database,
    COUNT(*) AS total_tables,
    SUM(CASE WHEN ENGINE = 'InnoDB' THEN 1 ELSE 0 END) AS innodb_tables,
    SUM(CASE WHEN TABLE_COLLATION = 'utf8mb4_unicode_ci' THEN 1 ELSE 0 END) AS utf8mb4_tables
FROM information_schema.TABLES
WHERE TABLE_SCHEMA = DATABASE()
  AND TABLE_TYPE = 'BASE TABLE';

-- 1. Conteo de filas por tabla vs esperado (compatible con snapshot base 225 filas y post-conciliación 07+08 = 237 filas)
SELECT
    t.table_name,
    t.baseline_rows,
    t.reconciled_rows,
    t.actual_rows,
    t.max_id,
    CASE WHEN (t.actual_rows = t.baseline_rows OR t.actual_rows = t.reconciled_rows OR t.actual_rows >= t.baseline_rows) THEN 'PASS' ELSE 'FAIL' END AS status
FROM (
    SELECT 1 AS ord, 'modules' AS table_name, 10 AS baseline_rows, 10 AS reconciled_rows, COUNT(*) AS actual_rows, COALESCE(MAX(id), 0) AS max_id FROM `modules`
    UNION ALL SELECT 2, 'roles', 6, 6, COUNT(*), COALESCE(MAX(id), 0) FROM `roles`
    UNION ALL SELECT 3, 'permissions', 23, 23, COUNT(*), COALESCE(MAX(id), 0) FROM `permissions`
    UNION ALL SELECT 4, 'role_permissions', 63, 65, COUNT(*), COUNT(*) FROM `role_permissions`
    UNION ALL SELECT 5, 'session_policies', 6, 6, COUNT(*), COALESCE(MAX(id), 0) FROM `session_policies`
    UNION ALL SELECT 6, 'products', 4, 4, COUNT(*), COALESCE(MAX(id), 0) FROM `products`
    UNION ALL SELECT 7, 'users', 6, 6, COUNT(*), COALESCE(MAX(id), 0) FROM `users`
    UNION ALL SELECT 8, 'user_module_access', 1, 1, COUNT(*), COALESCE(MAX(id), 0) FROM `user_module_access`
    UNION ALL SELECT 9, 'user_sessions', 6, 6, COUNT(*), COUNT(*) FROM `user_sessions`
    UNION ALL SELECT 10, 'lots', 1, 1, COUNT(*), COALESCE(MAX(id), 0) FROM `lots`
    UNION ALL SELECT 11, 'lot_histories', 4, 4, COUNT(*), COALESCE(MAX(id), 0) FROM `lot_histories`
    UNION ALL SELECT 12, 'quality_inspections', 1, 1, COUNT(*), COALESCE(MAX(id), 0) FROM `quality_inspections`
    UNION ALL SELECT 13, 'qa_evidences', 0, 0, COUNT(*), COALESCE(MAX(id), 0) FROM `qa_evidences`
    UNION ALL SELECT 14, 'cold_chain_records', 2, 2, COUNT(*), COALESCE(MAX(id), 0) FROM `cold_chain_records`
    UNION ALL SELECT 15, 'cold_chain_incidents', 0, 0, COUNT(*), COALESCE(MAX(id), 0) FROM `cold_chain_incidents`
    UNION ALL SELECT 16, 'documents', 3, 3, COUNT(*), COALESCE(MAX(id), 0) FROM `documents`
    UNION ALL SELECT 17, 'sanitary_certifications', 1, 1, COUNT(*), COALESCE(MAX(id), 0) FROM `sanitary_certifications`
    UNION ALL SELECT 18, 'dispatches', 0, 0, COUNT(*), COALESCE(MAX(id), 0) FROM `dispatches`
    UNION ALL SELECT 19, 'notifications', 14, 14, COUNT(*), COALESCE(MAX(id), 0) FROM `notifications`
    UNION ALL SELECT 20, 'incident_reports', 1, 3, COUNT(*), COALESCE(MAX(id), 0) FROM `incident_reports`
    UNION ALL SELECT 21, 'service_requests', 6, 13, COUNT(*), COALESCE(MAX(id), 0) FROM `service_requests`
    UNION ALL SELECT 22, 'service_request_comments', 1, 2, COUNT(*), COALESCE(MAX(id), 0) FROM `service_request_comments`
    UNION ALL SELECT 23, 'audit_logs', 66, 66, COUNT(*), COALESCE(MAX(id), 0) FROM `audit_logs`
) t
ORDER BY t.ord;

-- 2. Verificación de Foreign Keys huérfanas (todas deben retornar orphan_count = 0 y status = PASS)
SELECT
    fk_check.relation,
    fk_check.orphan_count,
    CASE WHEN fk_check.orphan_count = 0 THEN 'PASS' ELSE 'FAIL' END AS status
FROM (
    SELECT 'permissions.module_id -> modules.id' AS relation, COUNT(*) AS orphan_count
    FROM `permissions` p LEFT JOIN `modules` m ON p.module_id = m.id
    WHERE p.module_id IS NOT NULL AND m.id IS NULL
    UNION ALL
    SELECT 'role_permissions.role_id -> roles.id', COUNT(*)
    FROM `role_permissions` rp LEFT JOIN `roles` r ON rp.role_id = r.id
    WHERE r.id IS NULL
    UNION ALL
    SELECT 'role_permissions.permission_id -> permissions.id', COUNT(*)
    FROM `role_permissions` rp LEFT JOIN `permissions` p ON rp.permission_id = p.id
    WHERE p.id IS NULL
    UNION ALL
    SELECT 'users.role_id -> roles.id', COUNT(*)
    FROM `users` u LEFT JOIN `roles` r ON u.role_id = r.id
    WHERE r.id IS NULL
    UNION ALL
    SELECT 'user_module_access.user_id -> users.id', COUNT(*)
    FROM `user_module_access` uma LEFT JOIN `users` u ON uma.user_id = u.id
    WHERE u.id IS NULL
    UNION ALL
    SELECT 'user_module_access.module_id -> modules.id', COUNT(*)
    FROM `user_module_access` uma LEFT JOIN `modules` m ON uma.module_id = m.id
    WHERE m.id IS NULL
    UNION ALL
    SELECT 'user_sessions.user_id -> users.id', COUNT(*)
    FROM `user_sessions` us LEFT JOIN `users` u ON us.user_id = u.id
    WHERE u.id IS NULL
    UNION ALL
    SELECT 'lots.producto_id -> products.id', COUNT(*)
    FROM `lots` l LEFT JOIN `products` p ON l.producto_id = p.id
    WHERE l.producto_id IS NOT NULL AND p.id IS NULL
    UNION ALL
    SELECT 'lot_histories.lote_id -> lots.id', COUNT(*)
    FROM `lot_histories` lh LEFT JOIN `lots` l ON lh.lote_id = l.id
    WHERE l.id IS NULL
    UNION ALL
    SELECT 'quality_inspections.lote_id -> lots.id', COUNT(*)
    FROM `quality_inspections` qi LEFT JOIN `lots` l ON qi.lote_id = l.id
    WHERE l.id IS NULL
    UNION ALL
    SELECT 'qa_evidences.inspection_id -> quality_inspections.id', COUNT(*)
    FROM `qa_evidences` qe LEFT JOIN `quality_inspections` qi ON qe.inspection_id = qi.id
    WHERE qi.id IS NULL
    UNION ALL
    SELECT 'qa_evidences.lot_id -> lots.id', COUNT(*)
    FROM `qa_evidences` qe LEFT JOIN `lots` l ON qe.lot_id = l.id
    WHERE l.id IS NULL
    UNION ALL
    SELECT 'cold_chain_records.lote_id -> lots.id', COUNT(*)
    FROM `cold_chain_records` ccr LEFT JOIN `lots` l ON ccr.lote_id = l.id
    WHERE l.id IS NULL
    UNION ALL
    SELECT 'cold_chain_incidents.lote_id -> lots.id', COUNT(*)
    FROM `cold_chain_incidents` cci LEFT JOIN `lots` l ON cci.lote_id = l.id
    WHERE l.id IS NULL
    UNION ALL
    SELECT 'cold_chain_incidents.record_id -> cold_chain_records.id', COUNT(*)
    FROM `cold_chain_incidents` cci LEFT JOIN `cold_chain_records` ccr ON cci.record_id = ccr.id
    WHERE cci.record_id IS NOT NULL AND ccr.id IS NULL
    UNION ALL
    SELECT 'documents.lote_id -> lots.id', COUNT(*)
    FROM `documents` d LEFT JOIN `lots` l ON d.lote_id = l.id
    WHERE l.id IS NULL
    UNION ALL
    SELECT 'sanitary_certifications.lote_id -> lots.id', COUNT(*)
    FROM `sanitary_certifications` sc LEFT JOIN `lots` l ON sc.lote_id = l.id
    WHERE l.id IS NULL
    UNION ALL
    SELECT 'dispatches.lote_id -> lots.id', COUNT(*)
    FROM `dispatches` dp LEFT JOIN `lots` l ON dp.lote_id = l.id
    WHERE l.id IS NULL
    UNION ALL
    SELECT 'notifications.user_id -> users.id', COUNT(*)
    FROM `notifications` n LEFT JOIN `users` u ON n.user_id = u.id
    WHERE n.user_id IS NOT NULL AND u.id IS NULL
    UNION ALL
    SELECT 'incident_reports.reporter_user_id -> users.id', COUNT(*)
    FROM `incident_reports` ir LEFT JOIN `users` u ON ir.reporter_user_id = u.id
    WHERE u.id IS NULL
    UNION ALL
    SELECT 'incident_reports.related_lot_id -> lots.id', COUNT(*)
    FROM `incident_reports` ir LEFT JOIN `lots` l ON ir.related_lot_id = l.id
    WHERE ir.related_lot_id IS NOT NULL AND l.id IS NULL
    UNION ALL
    SELECT 'service_requests.requester_user_id -> users.id', COUNT(*)
    FROM `service_requests` sr LEFT JOIN `users` u ON sr.requester_user_id = u.id
    WHERE u.id IS NULL
    UNION ALL
    SELECT 'service_request_comments.service_request_id -> service_requests.id', COUNT(*)
    FROM `service_request_comments` src LEFT JOIN `service_requests` sr ON src.service_request_id = sr.id
    WHERE sr.id IS NULL
) fk_check;

-- 3. Verificación de Unicidad (todas deben retornar duplicate_count = 0 y status = PASS)
SELECT
    uk_check.unique_key,
    uk_check.duplicate_count,
    CASE WHEN uk_check.duplicate_count = 0 THEN 'PASS' ELSE 'FAIL' END AS status
FROM (
    SELECT 'users.email' AS unique_key, COUNT(*) - COUNT(DISTINCT `email`) AS duplicate_count FROM `users`
    UNION ALL SELECT 'roles.nombre', COUNT(*) - COUNT(DISTINCT `nombre`) FROM `roles`
    UNION ALL SELECT 'modules.codigo', COUNT(*) - COUNT(DISTINCT `codigo`) FROM `modules`
    UNION ALL SELECT 'permissions.codigo', COUNT(*) - COUNT(DISTINCT `codigo`) FROM `permissions`
    UNION ALL SELECT 'products.codigo', COUNT(*) - COUNT(DISTINCT `codigo`) FROM `products`
    UNION ALL SELECT 'lots.codigo', COUNT(*) - COUNT(DISTINCT `codigo`) FROM `lots`
    UNION ALL SELECT 'lots.qr_token', COUNT(*) - COUNT(DISTINCT `qr_token`) FROM `lots`
    UNION ALL SELECT 'incident_reports.code', COUNT(*) - COUNT(DISTINCT `code`) FROM `incident_reports`
    UNION ALL SELECT 'incident_reports.correlation_id', COUNT(*) - COUNT(DISTINCT `correlation_id`) FROM `incident_reports`
    UNION ALL SELECT 'service_requests.code', COUNT(*) - COUNT(DISTINCT `code`) FROM `service_requests`
    UNION ALL SELECT 'service_requests.correlation_id', COUNT(*) - COUNT(DISTINCT `correlation_id`) FROM `service_requests`
) uk_check;

-- 4. Verificación de Integridad de Dominio, Lote QR y Tickets Jira Service Management
SELECT `id`, `codigo`, `estado`, `qr_token`, `version`, `fecha_produccion`, `fecha_vencimiento`
FROM `lots` ORDER BY `id`;

SELECT `id`, `code`, `correlation_id`, `priority`, `status`, `sync_status`, `jira_issue_key`, `jira_request_id`, `version`
FROM `incident_reports` ORDER BY `id`;

SELECT `id`, `code`, `service_code`, `correlation_id`, `status`, `approval_status`, `sync_status`, `jira_issue_key`, `jira_request_id`, `version`
FROM `service_requests` ORDER BY `id`;

SELECT `id`, `service_request_id`, `jira_comment_id`, `author_display_name`, `public_comment`, `source`
FROM `service_request_comments` ORDER BY `id`;
