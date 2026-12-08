-- ============================================================================
-- ExporTrace RC.4 — Bloque A1 (OBS-RC4-02): Conformidad Térmica Estricta (Opción 2)
-- Archivo: 09_migration_rc4_a1_cold_chain_strict_qa.sql
-- Motor objetivo: MySQL 8.0.x (PROBADO EN LABORATORIO AISLADO — NO APLICAR EN
--                 SMARTERASP.NET SIN AUTORIZACIÓN EXPLÍCITA DEL BLOQUE D)
-- ============================================================================
-- Reglas vinculantes (DECISIÓN 02 — OPCIÓN 2 ESTRICTA):
--   1. Migración 100% aditiva y no destructiva.
--   2. Las columnas originales temperatura_celsius y estado_medicion en
--      cold_chain_records son INMUTABLES y nunca se sobrescriben.
--   3. CERO backfill automático de qa_disposition = 'FAVORABLE'. Todo incidente
--      histórico RESOLVED sin evaluación explícita QA permanece con
--      qa_disposition = NULL (clasificado como PENDING_QA_EVALUATION).
-- ============================================================================

-- 1. cold_chain_records: trazabilidad auditable de rectificación por error de digitación
SET @sql = (
    SELECT IF(
        COUNT(*) = 0,
        'ALTER TABLE cold_chain_records ADD COLUMN rectified_as_data_entry_error TINYINT(1) NOT NULL DEFAULT 0',
        'SELECT ''cold_chain_records.rectified_as_data_entry_error already exists'' AS info'
    )
    FROM INFORMATION_SCHEMA.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'cold_chain_records' AND COLUMN_NAME = 'rectified_as_data_entry_error'
);
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = (
    SELECT IF(
        COUNT(*) = 0,
        'ALTER TABLE cold_chain_records ADD COLUMN rectified_temperature DOUBLE NULL',
        'SELECT ''cold_chain_records.rectified_temperature already exists'' AS info'
    )
    FROM INFORMATION_SCHEMA.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'cold_chain_records' AND COLUMN_NAME = 'rectified_temperature'
);
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = (
    SELECT IF(
        COUNT(*) = 0,
        'ALTER TABLE cold_chain_records ADD COLUMN rectification_reason TEXT NULL',
        'SELECT ''cold_chain_records.rectification_reason already exists'' AS info'
    )
    FROM INFORMATION_SCHEMA.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'cold_chain_records' AND COLUMN_NAME = 'rectification_reason'
);
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = (
    SELECT IF(
        COUNT(*) = 0,
        'ALTER TABLE cold_chain_records ADD COLUMN rectified_by VARCHAR(150) NULL',
        'SELECT ''cold_chain_records.rectified_by already exists'' AS info'
    )
    FROM INFORMATION_SCHEMA.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'cold_chain_records' AND COLUMN_NAME = 'rectified_by'
);
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = (
    SELECT IF(
        COUNT(*) = 0,
        'ALTER TABLE cold_chain_records ADD COLUMN rectified_at DATETIME(6) NULL',
        'SELECT ''cold_chain_records.rectified_at already exists'' AS info'
    )
    FROM INFORMATION_SCHEMA.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'cold_chain_records' AND COLUMN_NAME = 'rectified_at'
);
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 2. cold_chain_incidents: categoría de incidencia, lectura de verificación y evaluación QA explícita
SET @sql = (
    SELECT IF(
        COUNT(*) = 0,
        'ALTER TABLE cold_chain_incidents ADD COLUMN incident_category VARCHAR(32) NOT NULL DEFAULT ''THERMAL_DEVIATION''',
        'SELECT ''cold_chain_incidents.incident_category already exists'' AS info'
    )
    FROM INFORMATION_SCHEMA.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'cold_chain_incidents' AND COLUMN_NAME = 'incident_category'
);
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = (
    SELECT IF(
        COUNT(*) = 0,
        'ALTER TABLE cold_chain_incidents ADD COLUMN rectified_temperature DOUBLE NULL',
        'SELECT ''cold_chain_incidents.rectified_temperature already exists'' AS info'
    )
    FROM INFORMATION_SCHEMA.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'cold_chain_incidents' AND COLUMN_NAME = 'rectified_temperature'
);
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = (
    SELECT IF(
        COUNT(*) = 0,
        'ALTER TABLE cold_chain_incidents ADD COLUMN verification_reading_id BIGINT NULL',
        'SELECT ''cold_chain_incidents.verification_reading_id already exists'' AS info'
    )
    FROM INFORMATION_SCHEMA.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'cold_chain_incidents' AND COLUMN_NAME = 'verification_reading_id'
);
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = (
    SELECT IF(
        COUNT(*) = 0,
        'ALTER TABLE cold_chain_incidents ADD COLUMN qa_disposition VARCHAR(24) NULL',
        'SELECT ''cold_chain_incidents.qa_disposition already exists'' AS info'
    )
    FROM INFORMATION_SCHEMA.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'cold_chain_incidents' AND COLUMN_NAME = 'qa_disposition'
);
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = (
    SELECT IF(
        COUNT(*) = 0,
        'ALTER TABLE cold_chain_incidents ADD COLUMN qa_evaluated_by VARCHAR(150) NULL',
        'SELECT ''cold_chain_incidents.qa_evaluated_by already exists'' AS info'
    )
    FROM INFORMATION_SCHEMA.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'cold_chain_incidents' AND COLUMN_NAME = 'qa_evaluated_by'
);
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = (
    SELECT IF(
        COUNT(*) = 0,
        'ALTER TABLE cold_chain_incidents ADD COLUMN qa_evaluated_at DATETIME(6) NULL',
        'SELECT ''cold_chain_incidents.qa_evaluated_at already exists'' AS info'
    )
    FROM INFORMATION_SCHEMA.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'cold_chain_incidents' AND COLUMN_NAME = 'qa_evaluated_at'
);
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = (
    SELECT IF(
        COUNT(*) = 0,
        'ALTER TABLE cold_chain_incidents ADD COLUMN qa_evaluation_notes TEXT NULL',
        'SELECT ''cold_chain_incidents.qa_evaluation_notes already exists'' AS info'
    )
    FROM INFORMATION_SCHEMA.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'cold_chain_incidents' AND COLUMN_NAME = 'qa_evaluation_notes'
);
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- Verificación explícita: NO se ejecuta ningún UPDATE a qa_disposition = 'FAVORABLE'.
-- Todos los incidentes históricos existentes mantienen qa_disposition = NULL (pendiente de revisión QA autorizada).
