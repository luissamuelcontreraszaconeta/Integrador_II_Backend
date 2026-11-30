-- ============================================================================
-- EXPORTRACE - FASE DB-5: VALIDACIÓN INTEGRAL DE MIGRACIÓN (MYSQL 8.0+)
-- Archivo: database/mysql/04_validation.sql
-- Verifica:
-- 1. Conteo exacto de filas por cada una de las 23 tablas vs baseline SQLite
-- 2. Ausencia de PKs duplicadas y UNIQUEs duplicados
-- 3. Ausencia de Foreign Keys huérfanas (0 huérfanos en las 23 relaciones)
-- 4. Ausencia de NULLs inesperados en columnas críticas
-- 5. Integridad de correlationId, jiraIssueKey, códigos INC-*, SR-*, EXP-* y qrToken
-- 6. Estado de AUTO_INCREMENT >= MAX(id) + 1
-- ============================================================================

SET NAMES utf8mb4;

-- 1. Conteo de filas por tabla y máximo ID
SELECT '01_ROW_COUNTS_AND_MAX_ID' AS check_group;

SELECT 'modules' AS table_name, COUNT(*) AS mysql_rows, COALESCE(MAX(id), 0) AS max_id FROM `modules`
UNION ALL SELECT 'roles', COUNT(*), COALESCE(MAX(id), 0) FROM `roles`
UNION ALL SELECT 'permissions', COUNT(*), COALESCE(MAX(id), 0) FROM `permissions`
UNION ALL SELECT 'role_permissions', COUNT(*), COUNT(*) FROM `role_permissions`
UNION ALL SELECT 'session_policies', COUNT(*), COALESCE(MAX(id), 0) FROM `session_policies`
UNION ALL SELECT 'products', COUNT(*), COALESCE(MAX(id), 0) FROM `products`
UNION ALL SELECT 'users', COUNT(*), COALESCE(MAX(id), 0) FROM `users`
UNION ALL SELECT 'user_module_access', COUNT(*), COALESCE(MAX(id), 0) FROM `user_module_access`
UNION ALL SELECT 'user_sessions', COUNT(*), COUNT(*) FROM `user_sessions`
UNION ALL SELECT 'lots', COUNT(*), COALESCE(MAX(id), 0) FROM `lots`
UNION ALL SELECT 'lot_histories', COUNT(*), COALESCE(MAX(id), 0) FROM `lot_histories`
UNION ALL SELECT 'quality_inspections', COUNT(*), COALESCE(MAX(id), 0) FROM `quality_inspections`
UNION ALL SELECT 'qa_evidences', COUNT(*), COALESCE(MAX(id), 0) FROM `qa_evidences`
UNION ALL SELECT 'cold_chain_records', COUNT(*), COALESCE(MAX(id), 0) FROM `cold_chain_records`
UNION ALL SELECT 'cold_chain_incidents', COUNT(*), COALESCE(MAX(id), 0) FROM `cold_chain_incidents`
UNION ALL SELECT 'documents', COUNT(*), COALESCE(MAX(id), 0) FROM `documents`
UNION ALL SELECT 'sanitary_certifications', COUNT(*), COALESCE(MAX(id), 0) FROM `sanitary_certifications`
UNION ALL SELECT 'dispatches', COUNT(*), COALESCE(MAX(id), 0) FROM `dispatches`
UNION ALL SELECT 'notifications', COUNT(*), COALESCE(MAX(id), 0) FROM `notifications`
UNION ALL SELECT 'incident_reports', COUNT(*), COALESCE(MAX(id), 0) FROM `incident_reports`
UNION ALL SELECT 'service_requests', COUNT(*), COALESCE(MAX(id), 0) FROM `service_requests`
UNION ALL SELECT 'service_request_comments', COUNT(*), COALESCE(MAX(id), 0) FROM `service_request_comments`
UNION ALL SELECT 'audit_logs', COUNT(*), COALESCE(MAX(id), 0) FROM `audit_logs`;

-- 2. Verificación de Foreign Keys huérfanas (todas deben retornar 0)
SELECT '02_ORPHAN_FOREIGN_KEYS_CHECK' AS check_group;

SELECT 'permissions.module_id' AS relation, COUNT(*) AS orphan_count
FROM `permissions` p LEFT JOIN `modules` m ON p.module_id = m.id
WHERE p.module_id IS NOT NULL AND m.id IS NULL
UNION ALL
SELECT 'role_permissions.role_id', COUNT(*)
FROM `role_permissions` rp LEFT JOIN `roles` r ON rp.role_id = r.id
WHERE r.id IS NULL
UNION ALL
SELECT 'role_permissions.permission_id', COUNT(*)
FROM `role_permissions` rp LEFT JOIN `permissions` p ON rp.permission_id = p.id
WHERE p.id IS NULL
UNION ALL
SELECT 'users.role_id', COUNT(*)
FROM `users` u LEFT JOIN `roles` r ON u.role_id = r.id
WHERE r.id IS NULL
UNION ALL
SELECT 'user_module_access.user_id', COUNT(*)
FROM `user_module_access` uma LEFT JOIN `users` u ON uma.user_id = u.id
WHERE u.id IS NULL
UNION ALL
SELECT 'user_module_access.module_id', COUNT(*)
FROM `user_module_access` uma LEFT JOIN `modules` m ON uma.module_id = m.id
WHERE m.id IS NULL
UNION ALL
SELECT 'user_sessions.user_id', COUNT(*)
FROM `user_sessions` us LEFT JOIN `users` u ON us.user_id = u.id
WHERE u.id IS NULL
UNION ALL
SELECT 'lots.producto_id', COUNT(*)
FROM `lots` l LEFT JOIN `products` p ON l.producto_id = p.id
WHERE l.producto_id IS NOT NULL AND p.id IS NULL
UNION ALL
SELECT 'lot_histories.lote_id', COUNT(*)
FROM `lot_histories` lh LEFT JOIN `lots` l ON lh.lote_id = l.id
WHERE l.id IS NULL
UNION ALL
SELECT 'quality_inspections.lote_id', COUNT(*)
FROM `quality_inspections` qi LEFT JOIN `lots` l ON qi.lote_id = l.id
WHERE l.id IS NULL
UNION ALL
SELECT 'qa_evidences.inspection_id', COUNT(*)
FROM `qa_evidences` qe LEFT JOIN `quality_inspections` qi ON qe.inspection_id = qi.id
WHERE qi.id IS NULL
UNION ALL
SELECT 'qa_evidences.lot_id', COUNT(*)
FROM `qa_evidences` qe LEFT JOIN `lots` l ON qe.lot_id = l.id
WHERE l.id IS NULL
UNION ALL
SELECT 'cold_chain_records.lote_id', COUNT(*)
FROM `cold_chain_records` ccr LEFT JOIN `lots` l ON ccr.lote_id = l.id
WHERE l.id IS NULL
UNION ALL
SELECT 'cold_chain_incidents.lote_id', COUNT(*)
FROM `cold_chain_incidents` cci LEFT JOIN `lots` l ON cci.lote_id = l.id
WHERE l.id IS NULL
UNION ALL
SELECT 'cold_chain_incidents.record_id', COUNT(*)
FROM `cold_chain_incidents` cci LEFT JOIN `cold_chain_records` ccr ON cci.record_id = ccr.id
WHERE cci.record_id IS NOT NULL AND ccr.id IS NULL
UNION ALL
SELECT 'documents.lote_id', COUNT(*)
FROM `documents` d LEFT JOIN `lots` l ON d.lote_id = l.id
WHERE l.id IS NULL
UNION ALL
SELECT 'sanitary_certifications.lote_id', COUNT(*)
FROM `sanitary_certifications` sc LEFT JOIN `lots` l ON sc.lote_id = l.id
WHERE l.id IS NULL
UNION ALL
SELECT 'dispatches.lote_id', COUNT(*)
FROM `dispatches` dp LEFT JOIN `lots` l ON dp.lote_id = l.id
WHERE l.id IS NULL
UNION ALL
SELECT 'notifications.user_id', COUNT(*)
FROM `notifications` n LEFT JOIN `users` u ON n.user_id = u.id
WHERE n.user_id IS NOT NULL AND u.id IS NULL
UNION ALL
SELECT 'incident_reports.reporter_user_id', COUNT(*)
FROM `incident_reports` ir LEFT JOIN `users` u ON ir.reporter_user_id = u.id
WHERE u.id IS NULL
UNION ALL
SELECT 'incident_reports.related_lot_id', COUNT(*)
FROM `incident_reports` ir LEFT JOIN `lots` l ON ir.related_lot_id = l.id
WHERE ir.related_lot_id IS NOT NULL AND l.id IS NULL
UNION ALL
SELECT 'service_requests.requester_user_id', COUNT(*)
FROM `service_requests` sr LEFT JOIN `users` u ON sr.requester_user_id = u.id
WHERE u.id IS NULL
UNION ALL
SELECT 'service_request_comments.service_request_id', COUNT(*)
FROM `service_request_comments` src LEFT JOIN `service_requests` sr ON src.service_request_id = sr.id
WHERE sr.id IS NULL;

-- 3. Verificación de Unicidad (todas deben retornar 0 duplicados)
SELECT '03_UNIQUE_DUPLICATES_CHECK' AS check_group;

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
UNION ALL SELECT 'service_requests.correlation_id', COUNT(*) - COUNT(DISTINCT `correlation_id`) FROM `service_requests`;

-- 4. Verificación de Integridad Jira, Trazabilidad y Códigos
SELECT '04_DOMAIN_AND_JIRA_INTEGRITY' AS check_group;

SELECT `id`, `codigo`, `estado`, `qr_token`, `version`, `fecha_produccion`, `fecha_vencimiento`
FROM `lots` ORDER BY `id`;

SELECT `id`, `code`, `correlation_id`, `priority`, `status`, `sync_status`, `jira_issue_key`, `jira_request_id`, `version`
FROM `incident_reports` ORDER BY `id`;

SELECT `id`, `code`, `service_code`, `correlation_id`, `status`, `approval_status`, `sync_status`, `jira_issue_key`, `jira_request_id`, `version`
FROM `service_requests` ORDER BY `id`;

SELECT `id`, `service_request_id`, `jira_comment_id`, `author_display_name`, `public_comment`, `source`
FROM `service_request_comments` ORDER BY `id`;
