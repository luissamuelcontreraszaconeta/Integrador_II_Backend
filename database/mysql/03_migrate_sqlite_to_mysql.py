#!/usr/bin/env python3
"""
EXPORTRACE - FASE DB-4: SCRIPT DE MIGRACIÓN REPRODUCIBLE SQLITE -> MYSQL 8.0+
Archivo: database/mysql/03_migrate_sqlite_to_mysql.py

Lee exportrace.db en modo estrictamente de solo lectura (?mode=ro) y migra o genera
el volcado SQL transaccional completo hacia MySQL 8.0+ respetando:
- Orden topológico de las 23 tablas reales
- PKs, FKs, UNIQUEs, correlationId, jiraIssueKey, jiraRequestId, códigos INC-*, SR-*, EXP-*, qrToken
- Conversión exacta de epoch milliseconds de SQLite a DATETIME(6) / DATE en zona America/Lima
- Ajuste final de secuencias AUTO_INCREMENT = MAX(id) + 1
"""

import argparse
import datetime
import pathlib
import sqlite3
import sys
from zoneinfo import ZoneInfo

LIMA_TZ = ZoneInfo("America/Lima")

ORDERED_TABLES = [
    "modules",
    "roles",
    "permissions",
    "role_permissions",
    "session_policies",
    "products",
    "users",
    "user_module_access",
    "user_sessions",
    "lots",
    "lot_histories",
    "quality_inspections",
    "qa_evidences",
    "cold_chain_records",
    "cold_chain_incidents",
    "documents",
    "sanitary_certifications",
    "dispatches",
    "notifications",
    "incident_reports",
    "service_requests",
    "service_request_comments",
    "audit_logs",
]

NON_AUTO_INCREMENT_TABLES = {"role_permissions", "user_sessions"}

DATETIME_COLUMNS = {
    "session_policies": {"updated_at"},
    "users": {"fecha_creacion", "ultimo_acceso"},
    "user_module_access": {"created_at"},
    "user_sessions": {"created_at", "expires_at", "last_activity_at", "revoked_at"},
    "lots": {"fecha_creacion", "fecha_actualizacion"},
    "lot_histories": {"fecha_cambio"},
    "quality_inspections": {"fecha_inspeccion", "fecha_creacion"},
    "qa_evidences": {"uploaded_at"},
    "cold_chain_records": {"fecha_hora"},
    "cold_chain_incidents": {"fecha_creacion", "fecha_resolucion", "fecha_revision"},
    "documents": {"fecha_subida"},
    "sanitary_certifications": {"fecha_emision", "fecha_solicitud", "fecha_vencimiento"},
    "dispatches": {"fecha_despacho", "fecha_estimada_llegada"},
    "notifications": {"created_at", "read_at"},
    "incident_reports": {
        "created_at",
        "updated_at",
        "resolved_at",
        "closed_at",
        "jira_last_sync_at",
        "sla_first_response_target_at",
        "first_response_at",
        "sla_resolution_target_at",
    },
    "service_requests": {"created_at", "updated_at", "jira_last_sync_at"},
    "service_request_comments": {"created_at"},
    "audit_logs": {"created_at"},
}

DATE_COLUMNS = {
    "lots": {"fecha_produccion", "fecha_vencimiento"},
}

BOOLEAN_COLUMNS = {
    "modules": {"activo"},
    "roles": {"activo"},
    "permissions": {"activo"},
    "session_policies": {"enabled"},
    "products": {"activo"},
    "users": {"activo"},
    "user_module_access": {"activo"},
    "qa_evidences": {"active"},
    "documents": {"active"},
    "notifications": {"is_read"},
    "incident_reports": {"sla_breached", "jira_attachment_synced"},
    "service_requests": {"requires_approval", "jira_attachment_synced"},
    "service_request_comments": {"public_comment"},
}


def format_datetime(val) -> str:
    if val is None:
        return "NULL"
    if isinstance(val, (int, float)) or (isinstance(val, str) and val.strip().lstrip("-").isdigit()):
        millis = int(val)
        dt = datetime.datetime.fromtimestamp(millis / 1000.0, tz=LIMA_TZ)
        return f"'{dt.strftime('%Y-%m-%d %H:%M:%S.%f')}'"
    text = str(val).strip().replace("T", " ").rstrip("Z")
    return f"'{sql_escape(text)}'"


def format_date(val) -> str:
    if val is None:
        return "NULL"
    if isinstance(val, (int, float)) or (isinstance(val, str) and val.strip().lstrip("-").isdigit()):
        millis = int(val)
        dt = datetime.datetime.fromtimestamp(millis / 1000.0, tz=LIMA_TZ).date()
        return f"'{dt.isoformat()}'"
    text = str(val).strip()[:10]
    return f"'{sql_escape(text)}'"


def sql_escape(s: str) -> str:
    return (
        s.replace("\\", "\\\\")
        .replace("'", "\\'")
        .replace("\r", "\\r")
        .replace("\n", "\\n")
    )


def format_sql_value(table: str, col: str, val) -> str:
    col_l = col.lower()
    if table == "lots" and col_l == "version" and val is None:
        return "0"
    if table == "products" and val is None:
        if col_l == "tipo_conservacion":
            return "'CONGELADO'"
        if col_l == "temp_optima_min":
            return "-25.0"
        if col_l == "temp_optima_max":
            return "-18.0"
        if col_l in ("temp_warning_max", "temp_critica_max"):
            return "-15.0"
    if table == "incident_reports" and col_l == "source" and val is None:
        return "'MANUAL_SUPPORT'"
    if table == "incident_reports" and col_l == "jira_attachment_synced" and val is None:
        return "0"

    if val is None:
        return "NULL"
    if col_l in DATETIME_COLUMNS.get(table, set()):
        return format_datetime(val)
    if col_l in DATE_COLUMNS.get(table, set()):
        return format_date(val)
    if col_l in BOOLEAN_COLUMNS.get(table, set()):
        b = 1 if str(val).strip().lower() in ("1", "true") or val is True or val == 1 else 0
        return str(b)
    if isinstance(val, (int, float)):
        return str(val)
    return f"'{sql_escape(str(val))}'"


def generate_migration_sql(sqlite_path: pathlib.Path) -> str:
    if not sqlite_path.exists():
        raise FileNotFoundError(f"No se encontró el archivo SQLite: {sqlite_path}")

    conn = sqlite3.connect(f"file:{sqlite_path.resolve()}?mode=ro", uri=True)
    cur = conn.cursor()

    lines = [
        "-- ============================================================================",
        "-- EXPORTRACE - MIGRACIÓN DE DATOS SQLITE -> MYSQL 8.0+",
        f"-- Origen SQLite (Read-Only): {sqlite_path.name}",
        "-- ============================================================================",
        "SET NAMES utf8mb4;",
        "SET FOREIGN_KEY_CHECKS = 0;",
        "START TRANSACTION;",
        "",
    ]

    for table in reversed(ORDERED_TABLES):
        lines.append(f"DELETE FROM `{table}`;")
    lines.append("")

    auto_increments = []

    for table in ORDERED_TABLES:
        cur.execute(f'PRAGMA table_info("{table}")')
        cols = [r[1] for r in cur.fetchall()]
        col_list_sql = ", ".join(f"`{c}`" for c in cols)
        select_cols = ", ".join(f'"{c}"' for c in cols)
        cur.execute(f'SELECT {select_cols} FROM "{table}"')
        rows = cur.fetchall()

        lines.append(f"-- Tabla: {table} ({len(rows)} filas)")
        for row in rows:
            vals = ", ".join(format_sql_value(table, cols[i], row[i]) for i in range(len(cols)))
            lines.append(f"INSERT INTO `{table}` ({col_list_sql}) VALUES ({vals});")
        lines.append("")

        if table not in NON_AUTO_INCREMENT_TABLES:
            cur.execute(f'SELECT COALESCE(MAX("id"), 0) FROM "{table}"')
            max_id = cur.fetchone()[0] or 0
            auto_increments.append((table, max(1, int(max_id) + 1)))

    lines.append("COMMIT;")
    lines.append("SET FOREIGN_KEY_CHECKS = 1;")
    lines.append("")
    lines.append("-- Ajuste de secuencias AUTO_INCREMENT")
    for table, next_val in auto_increments:
        lines.append(f"ALTER TABLE `{table}` AUTO_INCREMENT = {next_val};")

    conn.close()
    return "\n".join(lines) + "\n"


def main():
    parser = argparse.ArgumentParser(description="Exportar o migrar SQLite exportrace.db hacia MySQL 8.0+")
    parser.add_argument("--sqlite", default="exportrace.db", help="Ruta al archivo exportrace.db (solo lectura)")
    parser.add_argument("--output-sql", default="database/mysql/03_migrated_data_snapshot.sql", help="Archivo SQL de salida para MySQL 8+")
    args = parser.parse_args()

    sql_text = generate_migration_sql(pathlib.Path(args.sqlite))
    out_path = pathlib.Path(args.output_sql)
    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_text(sql_text, encoding="utf-8")
    print(f"[OK] Script SQL transaccional de migración generado en: {out_path} ({len(sql_text)} bytes)")


if __name__ == "__main__":
    sys.exit(main())
