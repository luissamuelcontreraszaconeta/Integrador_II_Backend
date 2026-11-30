-- ============================================================================
-- EXPORTRACE - FASE PG-03: VALIDACIÓN INTEGRAL POST-IMPORTACIÓN EN POSTGRESQL
-- Archivo: database/postgresql/cpanel/03_validation_postgresql.sql
-- Base de datos prevista en cPanel: ecorescateprueba_exportrace_pg
-- Esquema objetivo: public
-- Naturaleza del script: 100% SOLO LECTURA (SELECT únicamente).
--   NO contiene DROP, DELETE, TRUNCATE, UPDATE, INSERT ni ALTER.
--
-- PREVENCIÓN DE ERRORES DE CONTEXTO (como el #1109 de phpMyAdmin):
-- 1. Fija explícitamente `SET search_path TO public;`.
-- 2. Cualifica TODAS las 23 tablas funcionales como `public.<tabla>`.
-- 3. Reserva `information_schema` y `pg_catalog` exclusivamente para metadatos
--    filtrando `table_schema = 'public'` / `schemaname = 'public'`.
-- 4. Devuelve `PASS` o `FAIL` para cada validación objetiva.
-- ============================================================================

SET client_encoding = 'UTF8';
SET search_path TO public;

-- ============================================================================
-- BLOQUE 1: EXISTENCIA DE LAS 23 TABLAS EN ESQUEMA PUBLIC Y ENCODING UTF8
-- ============================================================================
SELECT
    '01_SCHEMA_TABLES_AND_ENCODING_SUMMARY' AS check_group,
    current_database() AS active_database,
    current_schema() AS active_schema,
    pg_encoding_to_char(encoding) AS database_encoding,
    (SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = 'public' AND table_type = 'BASE TABLE') AS total_tables_found,
    23 AS expected_tables,
    CASE
        WHEN (SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = 'public' AND table_type = 'BASE TABLE') = 23
         AND pg_encoding_to_char(encoding) = 'UTF8'
        THEN 'PASS'
        ELSE 'FAIL'
    END AS status
FROM pg_catalog.pg_database
WHERE datname = current_database();

-- ============================================================================
-- BLOQUE 2: INVENTARIO DE PK, FK, UNIQUE E ÍNDICES EN ESQUEMA PUBLIC
-- ============================================================================
SELECT
    '02_CONSTRAINTS_AND_INDEXES_SUMMARY' AS check_group,
    SUM(CASE WHEN constraint_type = 'PRIMARY KEY' THEN 1 ELSE 0 END) AS primary_keys_count,
    23 AS expected_primary_keys,
    SUM(CASE WHEN constraint_type = 'FOREIGN KEY' THEN 1 ELSE 0 END) AS foreign_keys_count,
    23 AS expected_foreign_keys,
    SUM(CASE WHEN constraint_type = 'UNIQUE' THEN 1 ELSE 0 END) AS unique_constraints_count,
    18 AS expected_unique_constraints,
    (SELECT COUNT(*) FROM pg_catalog.pg_indexes WHERE schemaname = 'public') AS total_indexes_count,
    CASE
        WHEN SUM(CASE WHEN constraint_type = 'PRIMARY KEY' THEN 1 ELSE 0 END) = 23
         AND SUM(CASE WHEN constraint_type = 'FOREIGN KEY' THEN 1 ELSE 0 END) = 23
         AND SUM(CASE WHEN constraint_type = 'UNIQUE' THEN 1 ELSE 0 END) = 18
         AND (SELECT COUNT(*) FROM pg_catalog.pg_indexes WHERE schemaname = 'public') >= 41
        THEN 'PASS'
        ELSE 'FAIL'
    END AS status
FROM information_schema.table_constraints
WHERE table_schema = 'public';

-- ============================================================================
-- BLOQUE 3: CONTEOS POR TABLA, MAX(ID) Y SECUENCIAS IDENTITY (23 TABLAS)
-- ============================================================================
SELECT
    t.ord,
    t.table_name,
    t.expected_rows,
    t.actual_rows,
    t.max_id,
    t.sequence_last_value,
    CASE
        WHEN t.expected_rows = t.actual_rows
         AND (t.sequence_last_value IS NULL OR t.sequence_last_value >= GREATEST(t.max_id, 1))
        THEN 'PASS'
        ELSE 'FAIL'
    END AS status
FROM (
    SELECT 1 AS ord, 'modules' AS table_name, 10 AS expected_rows, COUNT(*) AS actual_rows, COALESCE(MAX(id), 0) AS max_id,
           (SELECT last_value FROM pg_catalog.pg_sequences WHERE schemaname = 'public' AND sequencename = 'modules_id_seq') AS sequence_last_value
    FROM public.modules
    UNION ALL
    SELECT 2, 'roles', 6, COUNT(*), COALESCE(MAX(id), 0),
           (SELECT last_value FROM pg_catalog.pg_sequences WHERE schemaname = 'public' AND sequencename = 'roles_id_seq')
    FROM public.roles
    UNION ALL
    SELECT 3, 'permissions', 23, COUNT(*), COALESCE(MAX(id), 0),
           (SELECT last_value FROM pg_catalog.pg_sequences WHERE schemaname = 'public' AND sequencename = 'permissions_id_seq')
    FROM public.permissions
    UNION ALL
    SELECT 4, 'role_permissions', 63, COUNT(*), COUNT(*), NULL
    FROM public.role_permissions
    UNION ALL
    SELECT 5, 'session_policies', 6, COUNT(*), COALESCE(MAX(id), 0),
           (SELECT last_value FROM pg_catalog.pg_sequences WHERE schemaname = 'public' AND sequencename = 'session_policies_id_seq')
    FROM public.session_policies
    UNION ALL
    SELECT 6, 'products', 4, COUNT(*), COALESCE(MAX(id), 0),
           (SELECT last_value FROM pg_catalog.pg_sequences WHERE schemaname = 'public' AND sequencename = 'products_id_seq')
    FROM public.products
    UNION ALL
    SELECT 7, 'users', 6, COUNT(*), COALESCE(MAX(id), 0),
           (SELECT last_value FROM pg_catalog.pg_sequences WHERE schemaname = 'public' AND sequencename = 'users_id_seq')
    FROM public.users
    UNION ALL
    SELECT 8, 'user_module_access', 1, COUNT(*), COALESCE(MAX(id), 0),
           (SELECT last_value FROM pg_catalog.pg_sequences WHERE schemaname = 'public' AND sequencename = 'user_module_access_id_seq')
    FROM public.user_module_access
    UNION ALL
    SELECT 9, 'user_sessions', 6, COUNT(*), COUNT(*), NULL
    FROM public.user_sessions
    UNION ALL
    SELECT 10, 'lots', 1, COUNT(*), COALESCE(MAX(id), 0),
           (SELECT last_value FROM pg_catalog.pg_sequences WHERE schemaname = 'public' AND sequencename = 'lots_id_seq')
    FROM public.lots
    UNION ALL
    SELECT 11, 'lot_histories', 4, COUNT(*), COALESCE(MAX(id), 0),
           (SELECT last_value FROM pg_catalog.pg_sequences WHERE schemaname = 'public' AND sequencename = 'lot_histories_id_seq')
    FROM public.lot_histories
    UNION ALL
    SELECT 12, 'quality_inspections', 1, COUNT(*), COALESCE(MAX(id), 0),
           (SELECT last_value FROM pg_catalog.pg_sequences WHERE schemaname = 'public' AND sequencename = 'quality_inspections_id_seq')
    FROM public.quality_inspections
    UNION ALL
    SELECT 13, 'qa_evidences', 0, COUNT(*), COALESCE(MAX(id), 0),
           (SELECT last_value FROM pg_catalog.pg_sequences WHERE schemaname = 'public' AND sequencename = 'qa_evidences_id_seq')
    FROM public.qa_evidences
    UNION ALL
    SELECT 14, 'cold_chain_records', 2, COUNT(*), COALESCE(MAX(id), 0),
           (SELECT last_value FROM pg_catalog.pg_sequences WHERE schemaname = 'public' AND sequencename = 'cold_chain_records_id_seq')
    FROM public.cold_chain_records
    UNION ALL
    SELECT 15, 'cold_chain_incidents', 0, COUNT(*), COALESCE(MAX(id), 0),
           (SELECT last_value FROM pg_catalog.pg_sequences WHERE schemaname = 'public' AND sequencename = 'cold_chain_incidents_id_seq')
    FROM public.cold_chain_incidents
    UNION ALL
    SELECT 16, 'documents', 3, COUNT(*), COALESCE(MAX(id), 0),
           (SELECT last_value FROM pg_catalog.pg_sequences WHERE schemaname = 'public' AND sequencename = 'documents_id_seq')
    FROM public.documents
    UNION ALL
    SELECT 17, 'sanitary_certifications', 1, COUNT(*), COALESCE(MAX(id), 0),
           (SELECT last_value FROM pg_catalog.pg_sequences WHERE schemaname = 'public' AND sequencename = 'sanitary_certifications_id_seq')
    FROM public.sanitary_certifications
    UNION ALL
    SELECT 18, 'dispatches', 0, COUNT(*), COALESCE(MAX(id), 0),
           (SELECT last_value FROM pg_catalog.pg_sequences WHERE schemaname = 'public' AND sequencename = 'dispatches_id_seq')
    FROM public.dispatches
    UNION ALL
    SELECT 19, 'notifications', 14, COUNT(*), COALESCE(MAX(id), 0),
           (SELECT last_value FROM pg_catalog.pg_sequences WHERE schemaname = 'public' AND sequencename = 'notifications_id_seq')
    FROM public.notifications
    UNION ALL
    SELECT 20, 'incident_reports', 1, COUNT(*), COALESCE(MAX(id), 0),
           (SELECT last_value FROM pg_catalog.pg_sequences WHERE schemaname = 'public' AND sequencename = 'incident_reports_id_seq')
    FROM public.incident_reports
    UNION ALL
    SELECT 21, 'service_requests', 6, COUNT(*), COALESCE(MAX(id), 0),
           (SELECT last_value FROM pg_catalog.pg_sequences WHERE schemaname = 'public' AND sequencename = 'service_requests_id_seq')
    FROM public.service_requests
    UNION ALL
    SELECT 22, 'service_request_comments', 1, COUNT(*), COALESCE(MAX(id), 0),
           (SELECT last_value FROM pg_catalog.pg_sequences WHERE schemaname = 'public' AND sequencename = 'service_request_comments_id_seq')
    FROM public.service_request_comments
    UNION ALL
    SELECT 23, 'audit_logs', 66, COUNT(*), COALESCE(MAX(id), 0),
           (SELECT last_value FROM pg_catalog.pg_sequences WHERE schemaname = 'public' AND sequencename = 'audit_logs_id_seq')
    FROM public.audit_logs
) t
ORDER BY t.ord;

-- ============================================================================
-- BLOQUE 4: TOTAL GENERAL REAL DE REGISTROS (225 REGISTROS EN 23 TABLAS)
-- ============================================================================
SELECT
    '04_TOTAL_RECORDS_SUMMARY' AS check_group,
    225 AS expected_total_rows,
    SUM(t.actual_rows) AS actual_total_rows,
    CASE WHEN SUM(t.actual_rows) = 225 THEN 'PASS' ELSE 'FAIL' END AS status
FROM (
    SELECT COUNT(*) AS actual_rows FROM public.modules
    UNION ALL SELECT COUNT(*) FROM public.roles
    UNION ALL SELECT COUNT(*) FROM public.permissions
    UNION ALL SELECT COUNT(*) FROM public.role_permissions
    UNION ALL SELECT COUNT(*) FROM public.session_policies
    UNION ALL SELECT COUNT(*) FROM public.products
    UNION ALL SELECT COUNT(*) FROM public.users
    UNION ALL SELECT COUNT(*) FROM public.user_module_access
    UNION ALL SELECT COUNT(*) FROM public.user_sessions
    UNION ALL SELECT COUNT(*) FROM public.lots
    UNION ALL SELECT COUNT(*) FROM public.lot_histories
    UNION ALL SELECT COUNT(*) FROM public.quality_inspections
    UNION ALL SELECT COUNT(*) FROM public.qa_evidences
    UNION ALL SELECT COUNT(*) FROM public.cold_chain_records
    UNION ALL SELECT COUNT(*) FROM public.cold_chain_incidents
    UNION ALL SELECT COUNT(*) FROM public.documents
    UNION ALL SELECT COUNT(*) FROM public.sanitary_certifications
    UNION ALL SELECT COUNT(*) FROM public.dispatches
    UNION ALL SELECT COUNT(*) FROM public.notifications
    UNION ALL SELECT COUNT(*) FROM public.incident_reports
    UNION ALL SELECT COUNT(*) FROM public.service_requests
    UNION ALL SELECT COUNT(*) FROM public.service_request_comments
    UNION ALL SELECT COUNT(*) FROM public.audit_logs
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
    FROM public.permissions p LEFT JOIN public.modules m ON p.module_id = m.id
    WHERE p.module_id IS NOT NULL AND m.id IS NULL
    UNION ALL
    SELECT 'role_permissions.role_id -> roles.id', COUNT(*)
    FROM public.role_permissions rp LEFT JOIN public.roles r ON rp.role_id = r.id
    WHERE r.id IS NULL
    UNION ALL
    SELECT 'role_permissions.permission_id -> permissions.id', COUNT(*)
    FROM public.role_permissions rp LEFT JOIN public.permissions p ON rp.permission_id = p.id
    WHERE p.id IS NULL
    UNION ALL
    SELECT 'users.role_id -> roles.id', COUNT(*)
    FROM public.users u LEFT JOIN public.roles r ON u.role_id = r.id
    WHERE r.id IS NULL
    UNION ALL
    SELECT 'user_module_access.user_id -> users.id', COUNT(*)
    FROM public.user_module_access uma LEFT JOIN public.users u ON uma.user_id = u.id
    WHERE u.id IS NULL
    UNION ALL
    SELECT 'user_module_access.module_id -> modules.id', COUNT(*)
    FROM public.user_module_access uma LEFT JOIN public.modules m ON uma.module_id = m.id
    WHERE m.id IS NULL
    UNION ALL
    SELECT 'user_sessions.user_id -> users.id', COUNT(*)
    FROM public.user_sessions us LEFT JOIN public.users u ON us.user_id = u.id
    WHERE u.id IS NULL
    UNION ALL
    SELECT 'lots.producto_id -> products.id', COUNT(*)
    FROM public.lots l LEFT JOIN public.products p ON l.producto_id = p.id
    WHERE l.producto_id IS NOT NULL AND p.id IS NULL
    UNION ALL
    SELECT 'lot_histories.lote_id -> lots.id', COUNT(*)
    FROM public.lot_histories lh LEFT JOIN public.lots l ON lh.lote_id = l.id
    WHERE l.id IS NULL
    UNION ALL
    SELECT 'quality_inspections.lote_id -> lots.id', COUNT(*)
    FROM public.quality_inspections qi LEFT JOIN public.lots l ON qi.lote_id = l.id
    WHERE l.id IS NULL
    UNION ALL
    SELECT 'qa_evidences.inspection_id -> quality_inspections.id', COUNT(*)
    FROM public.qa_evidences qe LEFT JOIN public.quality_inspections qi ON qe.inspection_id = qi.id
    WHERE qi.id IS NULL
    UNION ALL
    SELECT 'qa_evidences.lot_id -> lots.id', COUNT(*)
    FROM public.qa_evidences qe LEFT JOIN public.lots l ON qe.lot_id = l.id
    WHERE l.id IS NULL
    UNION ALL
    SELECT 'cold_chain_records.lote_id -> lots.id', COUNT(*)
    FROM public.cold_chain_records ccr LEFT JOIN public.lots l ON ccr.lote_id = l.id
    WHERE l.id IS NULL
    UNION ALL
    SELECT 'cold_chain_incidents.lote_id -> lots.id', COUNT(*)
    FROM public.cold_chain_incidents cci LEFT JOIN public.lots l ON cci.lote_id = l.id
    WHERE l.id IS NULL
    UNION ALL
    SELECT 'cold_chain_incidents.record_id -> cold_chain_records.id', COUNT(*)
    FROM public.cold_chain_incidents cci LEFT JOIN public.cold_chain_records ccr ON cci.record_id = ccr.id
    WHERE cci.record_id IS NOT NULL AND ccr.id IS NULL
    UNION ALL
    SELECT 'documents.lote_id -> lots.id', COUNT(*)
    FROM public.documents d LEFT JOIN public.lots l ON d.lote_id = l.id
    WHERE l.id IS NULL
    UNION ALL
    SELECT 'sanitary_certifications.lote_id -> lots.id', COUNT(*)
    FROM public.sanitary_certifications sc LEFT JOIN public.lots l ON sc.lote_id = l.id
    WHERE l.id IS NULL
    UNION ALL
    SELECT 'dispatches.lote_id -> lots.id', COUNT(*)
    FROM public.dispatches dp LEFT JOIN public.lots l ON dp.lote_id = l.id
    WHERE l.id IS NULL
    UNION ALL
    SELECT 'notifications.user_id -> users.id', COUNT(*)
    FROM public.notifications n LEFT JOIN public.users u ON n.user_id = u.id
    WHERE n.user_id IS NOT NULL AND u.id IS NULL
    UNION ALL
    SELECT 'incident_reports.reporter_user_id -> users.id', COUNT(*)
    FROM public.incident_reports ir LEFT JOIN public.users u ON ir.reporter_user_id = u.id
    WHERE u.id IS NULL
    UNION ALL
    SELECT 'incident_reports.related_lot_id -> lots.id', COUNT(*)
    FROM public.incident_reports ir LEFT JOIN public.lots l ON ir.related_lot_id = l.id
    WHERE ir.related_lot_id IS NOT NULL AND l.id IS NULL
    UNION ALL
    SELECT 'service_requests.requester_user_id -> users.id', COUNT(*)
    FROM public.service_requests sr LEFT JOIN public.users u ON sr.requester_user_id = u.id
    WHERE u.id IS NULL
    UNION ALL
    SELECT 'service_request_comments.service_request_id -> service_requests.id', COUNT(*)
    FROM public.service_request_comments src LEFT JOIN public.service_requests sr ON src.service_request_id = sr.id
    WHERE sr.id IS NULL
) fk_check;

-- ============================================================================
-- BLOQUE 6: VERIFICACIÓN DE DUPLICADOS EN RESTRICCIONES UNIQUE (17 CLAVES)
-- ============================================================================
SELECT
    uk_check.unique_key,
    uk_check.duplicate_count,
    CASE WHEN uk_check.duplicate_count = 0 THEN 'PASS' ELSE 'FAIL' END AS status
FROM (
    SELECT 'users.email' AS unique_key, COUNT(*) - COUNT(DISTINCT email) AS duplicate_count FROM public.users
    UNION ALL SELECT 'roles.nombre', COUNT(*) - COUNT(DISTINCT nombre) FROM public.roles
    UNION ALL SELECT 'modules.codigo', COUNT(*) - COUNT(DISTINCT codigo) FROM public.modules
    UNION ALL SELECT 'permissions.codigo', COUNT(*) - COUNT(DISTINCT codigo) FROM public.permissions
    UNION ALL SELECT 'session_policies.role', COUNT(*) - COUNT(DISTINCT role) FROM public.session_policies
    UNION ALL SELECT 'products.codigo', COUNT(*) - COUNT(DISTINCT codigo) FROM public.products
    UNION ALL SELECT 'user_module_access.(user_id,module_id)', COUNT(*) - COUNT(DISTINCT (user_id::text || ':' || module_id::text)) FROM public.user_module_access
    UNION ALL SELECT 'lots.codigo', COUNT(*) - COUNT(DISTINCT codigo) FROM public.lots
    UNION ALL SELECT 'lots.qr_token', COUNT(*) - COUNT(DISTINCT qr_token) FROM public.lots
    UNION ALL SELECT 'quality_inspections.(lote_id,numero_inspeccion)', COUNT(*) - COUNT(DISTINCT (lote_id::text || ':' || numero_inspeccion::text)) FROM public.quality_inspections
    UNION ALL SELECT 'documents.(lote_id,tipo,version)', COUNT(*) - COUNT(DISTINCT (lote_id::text || ':' || tipo || ':' || version::text)) FROM public.documents
    UNION ALL SELECT 'sanitary_certifications.lote_id', COUNT(*) - COUNT(DISTINCT lote_id) FROM public.sanitary_certifications
    UNION ALL SELECT 'incident_reports.code', COUNT(*) - COUNT(DISTINCT code) FROM public.incident_reports
    UNION ALL SELECT 'incident_reports.correlation_id', COUNT(*) - COUNT(DISTINCT correlation_id) FROM public.incident_reports
    UNION ALL SELECT 'service_requests.code', COUNT(*) - COUNT(DISTINCT code) FROM public.service_requests
    UNION ALL SELECT 'service_requests.correlation_id', COUNT(*) - COUNT(DISTINCT correlation_id) FROM public.service_requests
    UNION ALL SELECT 'service_request_comments.jira_comment_id', COUNT(jira_comment_id) - COUNT(DISTINCT jira_comment_id) FROM public.service_request_comments
) uk_check;

-- ============================================================================
-- BLOQUE 7: VERIFICACIÓN DE REVOCACIÓN DE SESIONES ACTIVAS MIGRADAS
-- ============================================================================
SELECT
    '07_MIGRATED_SESSIONS_SECURITY_POLICY' AS check_group,
    COUNT(*) AS total_sessions_preserved,
    SUM(CASE WHEN status = 'ACTIVE' THEN 1 ELSE 0 END) AS active_sessions_remaining,
    SUM(CASE WHEN status = 'REVOKED' THEN 1 ELSE 0 END) AS revoked_sessions_count,
    CASE
        WHEN COUNT(*) = 6
         AND SUM(CASE WHEN status = 'ACTIVE' THEN 1 ELSE 0 END) = 0
        THEN 'PASS'
        ELSE 'FAIL'
    END AS status
FROM public.user_sessions;

-- ============================================================================
-- BLOQUE 8: INTEGRIDAD DE USUARIOS, ROLES Y MATRIZ RBAC
-- ============================================================================
SELECT
    u.id,
    u.email,
    u.nombre,
    u.apellido,
    r.nombre AS role_name,
    u.activo,
    COUNT(rp.permission_id) AS assigned_permissions_count
FROM public.users u
INNER JOIN public.roles r ON u.role_id = r.id
LEFT JOIN public.role_permissions rp ON r.id = rp.role_id
GROUP BY u.id, u.email, u.nombre, u.apellido, r.nombre, u.activo
ORDER BY u.id;

-- ============================================================================
-- BLOQUE 9: INTEGRIDAD DE LOTE, QA, FRÍO, DOCUMENTOS Y CERTIFICACIÓN SANIPES
-- ============================================================================
SELECT
    l.id AS lot_id,
    l.codigo AS lot_code,
    l.estado AS lot_status,
    l.qr_token,
    l.version,
    p.codigo AS product_code,
    qi.numero_inspeccion,
    qi.resultado_organoleptico AS qa_result,
    sc.numero_certificado AS sanipes_certificate,
    sc.estado AS certification_status,
    (SELECT COUNT(*) FROM public.documents d WHERE d.lote_id = l.id) AS documents_count,
    (SELECT COUNT(*) FROM public.cold_chain_records ccr WHERE ccr.lote_id = l.id) AS cold_chain_records_count,
    (SELECT COUNT(*) FROM public.lot_histories lh WHERE lh.lote_id = l.id) AS history_events_count
FROM public.lots l
LEFT JOIN public.products p ON l.producto_id = p.id
LEFT JOIN public.quality_inspections qi ON qi.lote_id = l.id
LEFT JOIN public.sanitary_certifications sc ON sc.lote_id = l.id
ORDER BY l.id;

-- ============================================================================
-- BLOQUE 10: INTEGRIDAD DE INCIDENCIAS, SOLICITUDES, CORRELATION IDS Y JIRA
-- ============================================================================
SELECT
    'INCIDENT' AS record_type,
    ir.id,
    ir.code,
    ir.category AS service_or_category,
    ir.correlation_id,
    ir.status AS local_status,
    'N/A' AS approval_status,
    ir.sync_status,
    ir.jira_issue_key,
    ir.jira_request_id,
    ir.version
FROM public.incident_reports ir
UNION ALL
SELECT
    'SERVICE_REQUEST' AS record_type,
    sr.id,
    sr.code,
    sr.service_code AS service_or_category,
    sr.correlation_id,
    sr.status AS local_status,
    sr.approval_status,
    sr.sync_status,
    sr.jira_issue_key,
    sr.jira_request_id,
    sr.version
FROM public.service_requests sr
ORDER BY record_type, id;

-- ============================================================================
-- BLOQUE 11: COMENTARIOS PÚBLICOS DE JIRA Y BITÁCORA DE AUDITORÍA
-- ============================================================================
SELECT
    src.id,
    src.service_request_id,
    sr.code AS service_request_code,
    sr.jira_issue_key,
    src.jira_comment_id,
    src.author_display_name,
    src.public_comment,
    src.source,
    src.body
FROM public.service_request_comments src
INNER JOIN public.service_requests sr ON src.service_request_id = sr.id
ORDER BY src.id;

SELECT
    al.module,
    al.result,
    COUNT(*) AS audit_events_count,
    MIN(al.created_at) AS first_event_at,
    MAX(al.created_at) AS last_event_at
FROM public.audit_logs al
GROUP BY al.module, al.result
ORDER BY audit_events_count DESC;
