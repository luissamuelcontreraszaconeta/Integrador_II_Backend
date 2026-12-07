-- ============================================================================
-- ExporTrace RC.4 — Bloque A2 (OBS-RC4-01): Anulación Lógica Documental + RBAC
-- Archivo: 10_migration_rc4_a2_document_annulment.sql
-- Motor objetivo: MySQL 8.0.x (PROBADO EN LABORATORIO AISLADO — NO APLICAR EN
--                 SMARTERASP.NET SIN AUTORIZACIÓN EXPLÍCITA DEL BLOQUE D)
-- ============================================================================
-- Reglas vinculantes:
--   1. Migración 100% aditiva, idempotente y retrocompatible con registros históricos.
--   2. No altera ni borra hashes históricos (sha256) ni rutas (file_path).
--   3. Clasifica registros históricos con active = 0 como SUPERSEDED (nunca ANNULLED).
--   4. Incorpora permiso granular DOCUMENT_ANNUL bajo principio de mínimo privilegio
--      (SUPERADMIN, ADMINISTRADOR, QA).
-- ============================================================================

-- 1. Columnas aditivas en tabla documents
SET @sql = (
    SELECT IF(
        COUNT(*) = 0,
        'ALTER TABLE documents ADD COLUMN document_status VARCHAR(24) NOT NULL DEFAULT ''ACTIVE''',
        'SELECT ''documents.document_status already exists'' AS info'
    )
    FROM INFORMATION_SCHEMA.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'documents' AND COLUMN_NAME = 'document_status'
);
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = (
    SELECT IF(
        COUNT(*) = 0,
        'ALTER TABLE documents ADD COLUMN annulled_reason VARCHAR(500) NULL',
        'SELECT ''documents.annulled_reason already exists'' AS info'
    )
    FROM INFORMATION_SCHEMA.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'documents' AND COLUMN_NAME = 'annulled_reason'
);
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = (
    SELECT IF(
        COUNT(*) = 0,
        'ALTER TABLE documents ADD COLUMN annulled_by VARCHAR(150) NULL',
        'SELECT ''documents.annulled_by already exists'' AS info'
    )
    FROM INFORMATION_SCHEMA.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'documents' AND COLUMN_NAME = 'annulled_by'
);
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = (
    SELECT IF(
        COUNT(*) = 0,
        'ALTER TABLE documents ADD COLUMN annulled_role VARCHAR(60) NULL',
        'SELECT ''documents.annulled_role already exists'' AS info'
    )
    FROM INFORMATION_SCHEMA.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'documents' AND COLUMN_NAME = 'annulled_role'
);
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = (
    SELECT IF(
        COUNT(*) = 0,
        'ALTER TABLE documents ADD COLUMN annulled_at DATETIME(6) NULL',
        'SELECT ''documents.annulled_at already exists'' AS info'
    )
    FROM INFORMATION_SCHEMA.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'documents' AND COLUMN_NAME = 'annulled_at'
);
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = (
    SELECT IF(
        COUNT(*) = 0,
        'ALTER TABLE documents ADD COLUMN lock_version BIGINT NOT NULL DEFAULT 0',
        'SELECT ''documents.lock_version already exists'' AS info'
    )
    FROM INFORMATION_SCHEMA.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'documents' AND COLUMN_NAME = 'lock_version'
);
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 2. Backfill retrocompatible: versiones previas archivadas (active = 0) pasan a SUPERSEDED
UPDATE documents
SET document_status = 'SUPERSEDED'
WHERE active = 0 AND document_status = 'ACTIVE';

-- 3. Permiso granular RBAC DOCUMENT_ANNUL (idempotente)
INSERT INTO permissions (codigo, nombre, descripcion, module_id, activo)
SELECT 'DOCUMENT_ANNUL',
       'Anular Documentos',
       'Permite anular lógicamente documentos cargados por equivocación con motivo obligatorio y auditoría',
       m.id,
       1
FROM modules m
WHERE m.codigo = 'LOTES'
  AND NOT EXISTS (SELECT 1 FROM permissions p WHERE p.codigo = 'DOCUMENT_ANNUL');

-- 4. Asignación bajo mínimo privilegio (SUPERADMIN, ADMINISTRADOR, QA)
INSERT INTO role_permissions (role_id, permission_id)
SELECT r.id, p.id
FROM roles r
JOIN permissions p ON p.codigo = 'DOCUMENT_ANNUL'
WHERE r.nombre IN ('SUPERADMIN', 'ADMINISTRADOR', 'QA')
  AND NOT EXISTS (
      SELECT 1 FROM role_permissions rp
      WHERE rp.role_id = r.id AND rp.permission_id = p.id
  );
