package com.exportrace.migration;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;

/**
 * EXPORTRACE - FASES PG-03, PG-04 y PG-07: HERRAMIENTA CONTROLADA DE MIGRACIÓN Y VALIDACIÓN
 * SQLite (exportrace.db, modo solo lectura) -> PostgreSQL (esquema public).
 *
 * Garantías:
 * 1. Abre SQLite estrictamente en modo read-only (open_mode=1), sin tocar exportrace.db.
 * 2. Ejecuta opcionalmente 01_schema_postgresql.sql sobre PostgreSQL si las tablas no existen.
 * 3. Migra las 23 tablas reales en orden topológico estricto dentro de una transacción ACID.
 * 4. Preserva PKs, FKs, UNIQUEs, correlationId, jiraIssueKey (EXT-1, EXT-5, EXT-7..EXT-11),
 *    jiraRequestId, códigos INC-*, SR-*, EXP-*, qrToken UUID v4, hashes BCrypt, @Version e historial.
 * 5. Aplica la política de seguridad de sesiones en cutover: conserva las 6 sesiones en user_sessions
 *    para trazabilidad histórica, pero revoca preventivamente cualquier sesión ACTIVE previa al cutover.
 * 6. Reajusta las 21 secuencias IDENTITY con setval(pg_get_serial_sequence(...), MAX(id), is_called).
 * 7. Ejecuta validación post-migración exhaustiva (23 tablas, 225 registros, 0 FKs huérfanas, 0 UNIQUE duplicados).
 */
public class SqliteToPostgresqlMigrationTool {

    private static final ZoneId LIMA_ZONE = ZoneId.of("America/Lima");

    public static final List<String> ORDERED_TABLES = SqliteToMysqlMigrationTool.ORDERED_TABLES;

    private static final Set<String> NON_IDENTITY_TABLES = Set.of(
            "role_permissions",
            "user_sessions"
    );

    private static final Map<String, Set<String>> DATETIME_COLUMNS = Map.ofEntries(
            Map.entry("session_policies", Set.of("updated_at")),
            Map.entry("users", Set.of("fecha_creacion", "ultimo_acceso")),
            Map.entry("user_module_access", Set.of("created_at")),
            Map.entry("user_sessions", Set.of("created_at", "expires_at", "last_activity_at", "revoked_at")),
            Map.entry("lots", Set.of("fecha_creacion", "fecha_actualizacion")),
            Map.entry("lot_histories", Set.of("fecha_cambio")),
            Map.entry("quality_inspections", Set.of("fecha_inspeccion", "fecha_creacion")),
            Map.entry("qa_evidences", Set.of("uploaded_at")),
            Map.entry("cold_chain_records", Set.of("fecha_hora")),
            Map.entry("cold_chain_incidents", Set.of("fecha_creacion", "fecha_resolucion", "fecha_revision")),
            Map.entry("documents", Set.of("fecha_subida")),
            Map.entry("sanitary_certifications", Set.of("fecha_emision", "fecha_solicitud", "fecha_vencimiento")),
            Map.entry("dispatches", Set.of("fecha_despacho", "fecha_estimada_llegada")),
            Map.entry("notifications", Set.of("created_at", "read_at")),
            Map.entry("incident_reports", Set.of("created_at", "updated_at", "resolved_at", "closed_at", "jira_last_sync_at", "sla_first_response_target_at", "first_response_at", "sla_resolution_target_at")),
            Map.entry("service_requests", Set.of("created_at", "updated_at", "jira_last_sync_at")),
            Map.entry("service_request_comments", Set.of("created_at")),
            Map.entry("audit_logs", Set.of("created_at"))
    );

    private static final Map<String, Set<String>> DATE_COLUMNS = Map.of(
            "lots", Set.of("fecha_produccion", "fecha_vencimiento")
    );

    private static final Map<String, Set<String>> BOOLEAN_COLUMNS = Map.ofEntries(
            Map.entry("modules", Set.of("activo")),
            Map.entry("roles", Set.of("activo")),
            Map.entry("permissions", Set.of("activo")),
            Map.entry("session_policies", Set.of("enabled")),
            Map.entry("products", Set.of("activo")),
            Map.entry("users", Set.of("activo")),
            Map.entry("user_module_access", Set.of("activo")),
            Map.entry("qa_evidences", Set.of("active")),
            Map.entry("documents", Set.of("active")),
            Map.entry("notifications", Set.of("is_read")),
            Map.entry("incident_reports", Set.of("sla_breached", "jira_attachment_synced")),
            Map.entry("service_requests", Set.of("requires_approval", "jira_attachment_synced")),
            Map.entry("service_request_comments", Set.of("public_comment"))
    );

    public record TableMigrationResult(
            String tableName,
            int sqliteRows,
            int pgRows,
            long maxId,
            long sequenceLastValue,
            boolean passed,
            String observation
    ) {}

    public record MigrationReport(
            List<TableMigrationResult> tableResults,
            int totalSqliteRows,
            int totalPgRows,
            int totalOrphanFks,
            int totalDuplicateUniques,
            int activeSessionsRemaining,
            boolean allPassed
    ) {}

    public static MigrationReport executeMigrationAndValidation(
            Path sqliteFile,
            String pgJdbcUrl,
            String pgUser,
            String pgPassword,
            Path schemaSqlFile
    ) throws Exception {
        if (!Files.exists(sqliteFile)) {
            throw new IllegalArgumentException("No existe el archivo SQLite origen: " + sqliteFile.toAbsolutePath());
        }

        Properties sqliteProps = new Properties();
        sqliteProps.setProperty("open_mode", "1"); // SQLITE_OPEN_READONLY
        String sqliteJdbcUrl = "jdbc:sqlite:" + sqliteFile.toAbsolutePath();

        try (Connection sqliteConn = DriverManager.getConnection(sqliteJdbcUrl, sqliteProps);
             Connection pgConn = DriverManager.getConnection(pgJdbcUrl, pgUser, pgPassword)) {

            if (schemaSqlFile != null && Files.exists(schemaSqlFile)) {
                executeSqlScript(pgConn, Files.readString(schemaSqlFile));
            }

            pgConn.setAutoCommit(false);
            try {
                try (Statement stmt = pgConn.createStatement()) {
                    for (int i = ORDERED_TABLES.size() - 1; i >= 0; i--) {
                        stmt.execute("DELETE FROM public." + ORDERED_TABLES.get(i));
                    }
                }

                for (String table : ORDERED_TABLES) {
                    migrateSingleTable(sqliteConn, pgConn, table);
                }

                adjustIdentitySequences(pgConn);
                pgConn.commit();
            } catch (Exception e) {
                pgConn.rollback();
                throw e;
            } finally {
                pgConn.setAutoCommit(true);
            }

            return validateMigratedData(sqliteConn, pgConn);
        }
    }

    public static void executeSqlScript(Connection pgConn, String sqlContent) throws SQLException {
        StringBuilder current = new StringBuilder();
        for (String line : sqlContent.split("\r?\n")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("--")) {
                continue;
            }
            current.append(line).append("\n");
            if (trimmed.endsWith(";")) {
                String sql = current.toString().trim();
                sql = sql.substring(0, sql.length() - 1).trim();
                if (!sql.isEmpty()) {
                    try (Statement st = pgConn.createStatement()) {
                        st.execute(sql);
                    }
                }
                current.setLength(0);
            }
        }
    }

    private static void migrateSingleTable(Connection sqliteConn, Connection pgConn, String table) throws SQLException {
        List<String> columns = new ArrayList<>();
        try (Statement st = sqliteConn.createStatement();
             ResultSet rsCols = st.executeQuery("PRAGMA table_info(\"" + table + "\")")) {
            while (rsCols.next()) {
                columns.add(rsCols.getString("name"));
            }
        }

        if (columns.isEmpty()) {
            throw new IllegalStateException("La tabla '" + table + "' no existe en SQLite.");
        }

        String colListPg = String.join(", ", columns);
        String placeholders = String.join(", ", Collections.nCopies(columns.size(), "?"));
        String insertSql = "INSERT INTO public." + table + " (" + colListPg + ") VALUES (" + placeholders + ")";
        String selectSql = "SELECT " + String.join(", ", columns.stream().map(c -> "\"" + c + "\"").toList())
                + " FROM \"" + table + "\"";

        Set<String> dateTimeCols = DATETIME_COLUMNS.getOrDefault(table, Set.of());
        Set<String> dateCols = DATE_COLUMNS.getOrDefault(table, Set.of());
        Set<String> boolCols = BOOLEAN_COLUMNS.getOrDefault(table, Set.of());

        try (Statement readStmt = sqliteConn.createStatement();
             ResultSet rs = readStmt.executeQuery(selectSql);
             PreparedStatement ps = pgConn.prepareStatement(insertSql)) {

            while (rs.next()) {
                Map<String, Object> rowMap = new HashMap<>();
                for (int i = 0; i < columns.size(); i++) {
                    rowMap.put(columns.get(i).toLowerCase(), rs.getObject(i + 1));
                }
                boolean isMigratedActiveSession = "user_sessions".equals(table)
                        && "ACTIVE".equalsIgnoreCase(String.valueOf(rowMap.get("status")));

                for (int i = 0; i < columns.size(); i++) {
                    String col = columns.get(i);
                    String colL = col.toLowerCase();
                    int paramIdx = i + 1;
                    Object raw = rs.getObject(paramIdx);

                    if ("lots".equals(table) && "version".equals(colL) && raw == null) {
                        ps.setLong(paramIdx, 0L);
                        continue;
                    }
                    if ("products".equals(table) && raw == null) {
                        if ("tipo_conservacion".equals(colL)) {
                            ps.setString(paramIdx, "CONGELADO");
                            continue;
                        } else if ("temp_optima_min".equals(colL)) {
                            ps.setDouble(paramIdx, -25.0);
                            continue;
                        } else if ("temp_optima_max".equals(colL)) {
                            ps.setDouble(paramIdx, -18.0);
                            continue;
                        } else if ("temp_warning_max".equals(colL) || "temp_critica_max".equals(colL)) {
                            ps.setDouble(paramIdx, -15.0);
                            continue;
                        }
                    }
                    if ("incident_reports".equals(table) && "source".equals(colL) && raw == null) {
                        ps.setString(paramIdx, "MANUAL_SUPPORT");
                        continue;
                    }
                    if ("incident_reports".equals(table) && "jira_attachment_synced".equals(colL) && raw == null) {
                        ps.setBoolean(paramIdx, false);
                        continue;
                    }

                    if (isMigratedActiveSession) {
                        if ("status".equals(colL)) {
                            ps.setString(paramIdx, "REVOKED");
                            continue;
                        }
                        if ("revocation_reason".equals(colL) && raw == null) {
                            ps.setString(paramIdx, "Revocación preventiva por migración de base de datos a PostgreSQL (Cutover Security Policy)");
                            continue;
                        }
                        if ("revoked_at".equals(colL) && raw == null) {
                            Object exp = rowMap.get("expires_at") != null ? rowMap.get("expires_at") : rowMap.get("last_activity_at");
                            ps.setTimestamp(paramIdx, parseSqliteTimestamp(exp));
                            continue;
                        }
                    }

                    if (raw == null) {
                        ps.setObject(paramIdx, null);
                    } else if (dateTimeCols.contains(colL)) {
                        ps.setTimestamp(paramIdx, parseSqliteTimestamp(raw));
                    } else if (dateCols.contains(colL)) {
                        ps.setDate(paramIdx, parseSqliteDate(raw));
                    } else if (boolCols.contains(colL)) {
                        ps.setBoolean(paramIdx, parseSqliteBoolean(raw));
                    } else {
                        ps.setObject(paramIdx, raw);
                    }
                }
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private static Timestamp parseSqliteTimestamp(Object raw) {
        if (raw == null) return null;
        if (raw instanceof Number num) {
            LocalDateTime ldt = Instant.ofEpochMilli(num.longValue()).atZone(LIMA_ZONE).toLocalDateTime();
            return Timestamp.valueOf(ldt);
        }
        String text = raw.toString().trim();
        if (text.isEmpty()) return null;
        if (text.matches("^-?\\d+$")) {
            LocalDateTime ldt = Instant.ofEpochMilli(Long.parseLong(text)).atZone(LIMA_ZONE).toLocalDateTime();
            return Timestamp.valueOf(ldt);
        }
        String normalized = text.replace('T', ' ');
        if (normalized.endsWith("Z")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return Timestamp.valueOf(normalized);
    }

    private static java.sql.Date parseSqliteDate(Object raw) {
        if (raw == null) return null;
        if (raw instanceof Number num) {
            LocalDate ld = Instant.ofEpochMilli(num.longValue()).atZone(LIMA_ZONE).toLocalDate();
            return java.sql.Date.valueOf(ld);
        }
        String text = raw.toString().trim();
        if (text.isEmpty()) return null;
        if (text.matches("^-?\\d+$")) {
            LocalDate ld = Instant.ofEpochMilli(Long.parseLong(text)).atZone(LIMA_ZONE).toLocalDate();
            return java.sql.Date.valueOf(ld);
        }
        return java.sql.Date.valueOf(LocalDate.parse(text.substring(0, 10)));
    }

    private static boolean parseSqliteBoolean(Object raw) {
        if (raw instanceof Boolean b) return b;
        if (raw instanceof Number n) return n.intValue() != 0;
        String s = raw.toString().trim();
        return "1".equals(s) || "true".equalsIgnoreCase(s);
    }

    private static void adjustIdentitySequences(Connection pgConn) throws SQLException {
        try (Statement stmt = pgConn.createStatement()) {
            for (String table : ORDERED_TABLES) {
                if (NON_IDENTITY_TABLES.contains(table)) {
                    continue;
                }
                String sql = String.format(
                        "SELECT setval(pg_get_serial_sequence('public.%s', 'id'), " +
                        "COALESCE((SELECT MAX(id) FROM public.%s), 1), " +
                        "EXISTS (SELECT 1 FROM public.%s))",
                        table, table, table
                );
                stmt.execute(sql);
            }
        }
    }

    public static MigrationReport validateMigratedData(Connection sqliteConn, Connection pgConn) throws SQLException {
        List<TableMigrationResult> results = new ArrayList<>();
        boolean allTablesPassed = true;
        int totalSqlite = 0;
        int totalPg = 0;

        for (String table : ORDERED_TABLES) {
            int sqliteCount = queryCount(sqliteConn, "SELECT COUNT(*) FROM \"" + table + "\"");
            int pgCount = queryCount(pgConn, "SELECT COUNT(*) FROM public." + table);
            totalSqlite += sqliteCount;
            totalPg += pgCount;

            long maxId = NON_IDENTITY_TABLES.contains(table)
                    ? pgCount
                    : queryLong(pgConn, "SELECT COALESCE(MAX(id), 0) FROM public." + table);
            long seqVal = NON_IDENTITY_TABLES.contains(table)
                    ? -1L
                    : queryLong(pgConn, "SELECT COALESCE(last_value, 1) FROM pg_catalog.pg_sequences WHERE schemaname = 'public' AND sequencename = '" + table + "_id_seq'");

            boolean passed = (sqliteCount == pgCount);
            if (!passed) {
                allTablesPassed = false;
            }
            String obs = passed
                    ? (NON_IDENTITY_TABLES.contains(table) ? "PK compuesta/UUID preservada 100%" : "PKs 1.." + maxId + " e IDENTITY seq=" + seqVal + " sincronizados")
                    : "Discrepancia SQLite=" + sqliteCount + " vs PostgreSQL=" + pgCount;

            results.add(new TableMigrationResult(table, sqliteCount, pgCount, maxId, seqVal, passed, obs));
        }

        String[] orphanQueries = {
                "SELECT COUNT(*) FROM public.permissions p LEFT JOIN public.modules m ON p.module_id = m.id WHERE p.module_id IS NOT NULL AND m.id IS NULL",
                "SELECT COUNT(*) FROM public.role_permissions rp LEFT JOIN public.roles r ON rp.role_id = r.id WHERE r.id IS NULL",
                "SELECT COUNT(*) FROM public.role_permissions rp LEFT JOIN public.permissions p ON rp.permission_id = p.id WHERE p.id IS NULL",
                "SELECT COUNT(*) FROM public.users u LEFT JOIN public.roles r ON u.role_id = r.id WHERE r.id IS NULL",
                "SELECT COUNT(*) FROM public.user_module_access uma LEFT JOIN public.users u ON uma.user_id = u.id WHERE u.id IS NULL",
                "SELECT COUNT(*) FROM public.user_module_access uma LEFT JOIN public.modules m ON uma.module_id = m.id WHERE m.id IS NULL",
                "SELECT COUNT(*) FROM public.user_sessions us LEFT JOIN public.users u ON us.user_id = u.id WHERE u.id IS NULL",
                "SELECT COUNT(*) FROM public.lots l LEFT JOIN public.products p ON l.producto_id = p.id WHERE l.producto_id IS NOT NULL AND p.id IS NULL",
                "SELECT COUNT(*) FROM public.lot_histories lh LEFT JOIN public.lots l ON lh.lote_id = l.id WHERE l.id IS NULL",
                "SELECT COUNT(*) FROM public.quality_inspections qi LEFT JOIN public.lots l ON qi.lote_id = l.id WHERE l.id IS NULL",
                "SELECT COUNT(*) FROM public.qa_evidences qe LEFT JOIN public.quality_inspections qi ON qe.inspection_id = qi.id WHERE qi.id IS NULL",
                "SELECT COUNT(*) FROM public.qa_evidences qe LEFT JOIN public.lots l ON qe.lot_id = l.id WHERE l.id IS NULL",
                "SELECT COUNT(*) FROM public.cold_chain_records ccr LEFT JOIN public.lots l ON ccr.lote_id = l.id WHERE l.id IS NULL",
                "SELECT COUNT(*) FROM public.cold_chain_incidents cci LEFT JOIN public.lots l ON cci.lote_id = l.id WHERE l.id IS NULL",
                "SELECT COUNT(*) FROM public.cold_chain_incidents cci LEFT JOIN public.cold_chain_records ccr ON cci.record_id = ccr.id WHERE cci.record_id IS NOT NULL AND ccr.id IS NULL",
                "SELECT COUNT(*) FROM public.documents d LEFT JOIN public.lots l ON d.lote_id = l.id WHERE l.id IS NULL",
                "SELECT COUNT(*) FROM public.sanitary_certifications sc LEFT JOIN public.lots l ON sc.lote_id = l.id WHERE l.id IS NULL",
                "SELECT COUNT(*) FROM public.dispatches dp LEFT JOIN public.lots l ON dp.lote_id = l.id WHERE l.id IS NULL",
                "SELECT COUNT(*) FROM public.notifications n LEFT JOIN public.users u ON n.user_id = u.id WHERE n.user_id IS NOT NULL AND u.id IS NULL",
                "SELECT COUNT(*) FROM public.incident_reports ir LEFT JOIN public.users u ON ir.reporter_user_id = u.id WHERE u.id IS NULL",
                "SELECT COUNT(*) FROM public.incident_reports ir LEFT JOIN public.lots l ON ir.related_lot_id = l.id WHERE ir.related_lot_id IS NOT NULL AND l.id IS NULL",
                "SELECT COUNT(*) FROM public.service_requests sr LEFT JOIN public.users u ON sr.requester_user_id = u.id WHERE u.id IS NULL",
                "SELECT COUNT(*) FROM public.service_request_comments src LEFT JOIN public.service_requests sr ON src.service_request_id = sr.id WHERE sr.id IS NULL"
        };

        int totalOrphans = 0;
        for (String q : orphanQueries) {
            totalOrphans += queryCount(pgConn, q);
        }

        String[] uniqueChecks = {
                "SELECT COUNT(*) - COUNT(DISTINCT email) FROM public.users",
                "SELECT COUNT(*) - COUNT(DISTINCT nombre) FROM public.roles",
                "SELECT COUNT(*) - COUNT(DISTINCT codigo) FROM public.modules",
                "SELECT COUNT(*) - COUNT(DISTINCT codigo) FROM public.permissions",
                "SELECT COUNT(*) - COUNT(DISTINCT codigo) FROM public.products",
                "SELECT COUNT(*) - COUNT(DISTINCT codigo) FROM public.lots",
                "SELECT COUNT(*) - COUNT(DISTINCT qr_token) FROM public.lots",
                "SELECT COUNT(*) - COUNT(DISTINCT code) FROM public.incident_reports",
                "SELECT COUNT(*) - COUNT(DISTINCT correlation_id) FROM public.incident_reports",
                "SELECT COUNT(*) - COUNT(DISTINCT code) FROM public.service_requests",
                "SELECT COUNT(*) - COUNT(DISTINCT correlation_id) FROM public.service_requests"
        };

        int totalDuplicates = 0;
        for (String q : uniqueChecks) {
            totalDuplicates += queryCount(pgConn, q);
        }

        int activeSessions = queryCount(pgConn, "SELECT COUNT(*) FROM public.user_sessions WHERE status = 'ACTIVE'");

        boolean allPassed = allTablesPassed
                && totalSqlite == 225
                && totalPg == 225
                && totalOrphans == 0
                && totalDuplicates == 0
                && activeSessions == 0;

        return new MigrationReport(results, totalSqlite, totalPg, totalOrphans, totalDuplicates, activeSessions, allPassed);
    }

    private static int queryCount(Connection conn, String sql) throws SQLException {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    private static long queryLong(Connection conn, String sql) throws SQLException {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getLong(1) : 0L;
        }
    }
}
