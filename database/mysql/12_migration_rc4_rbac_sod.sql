-- ============================================================================
-- ExporTrace RC.4 — Separación de Funciones RBAC Documental y Térmica (Opción A)
-- Archivo: 12_migration_rc4_rbac_sod.sql
-- Motor objetivo: MySQL 8.0.x (PROBADO EN LABORATORIO AISLADO — NO APLICAR EN
--                 SMARTERASP.NET SIN AUTORIZACIÓN EXPLÍCITA DEL BLOQUE D)
-- ============================================================================
-- Reglas vinculantes:
--   1. Migración 100% aditiva e idempotente (sin pérdida de datos ni nuevos roles).
--   2. Incorpora tabla user_permissions para asignación individual de permisos
--      sensibles (diferenciando QA operativo de Responsable QA sin crear nuevos roles).
--   3. Incorpora 1 permiso granular justificado: COLD_CHAIN_QA_EVALUATE (módulo FRIO).
--   4. Retira DOCUMENT_ANNUL del rol QA base (conservándolo en ADMINISTRADOR y
--      SUPERADMIN) y delega DOCUMENT_ANNUL + COLD_CHAIN_QA_EVALUATE por usuario
--      únicamente al Responsable QA titular autorizado (qa@exportrace.pe).
-- ============================================================================

-- 1. Tabla aditiva user_permissions (análoga a user_module_access)
CREATE TABLE IF NOT EXISTS user_permissions (
    id BIGINT NOT NULL AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    permission_id BIGINT NOT NULL,
    granted_by VARCHAR(150) NULL,
    reason VARCHAR(300) NULL,
    activo TINYINT(1) NOT NULL DEFAULT 1,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    CONSTRAINT uk_user_permissions_user_perm UNIQUE (user_id, permission_id),
    CONSTRAINT fk_user_permissions_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE,
    CONSTRAINT fk_user_permissions_permission FOREIGN KEY (permission_id) REFERENCES permissions (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 2. Permiso granular COLD_CHAIN_QA_EVALUATE (idempotente)
INSERT INTO permissions (codigo, nombre, descripcion, module_id, activo)
SELECT 'COLD_CHAIN_QA_EVALUATE',
       'Evaluar Conformidad Térmica QA',
       'Permite emitir dictamen sanitario QA (FAVORABLE/DESFAVORABLE) sobre incidencias térmicas subsanadas',
       m.id,
       1
FROM modules m
WHERE m.codigo = 'FRIO'
  AND NOT EXISTS (SELECT 1 FROM permissions p WHERE p.codigo = 'COLD_CHAIN_QA_EVALUATE');

-- 3. Asignar COLD_CHAIN_QA_EVALUATE al rol SUPERADMIN (contingencia auditada, respetando P0)
INSERT INTO role_permissions (role_id, permission_id)
SELECT r.id, p.id
FROM roles r
JOIN permissions p ON p.codigo = 'COLD_CHAIN_QA_EVALUATE'
WHERE r.nombre = 'SUPERADMIN'
  AND NOT EXISTS (
      SELECT 1 FROM role_permissions rp
      WHERE rp.role_id = r.id AND rp.permission_id = p.id
  );

-- 4. Separación de funciones en rol QA base: retirar DOCUMENT_ANNUL del rol genérico QA
--    (permanece por rol en ADMINISTRADOR y SUPERADMIN; QA responsable lo recibe por user_permissions)
DELETE rp
FROM role_permissions rp
JOIN roles r ON r.id = rp.role_id
JOIN permissions p ON p.id = rp.permission_id
WHERE r.nombre = 'QA'
  AND p.codigo = 'DOCUMENT_ANNUL';

-- 5. Delegación explícita individual al Responsable QA titular (qa@exportrace.pe)
INSERT INTO user_permissions (user_id, permission_id, granted_by, reason, activo, created_at)
SELECT u.id,
       p.id,
       'superadmin@exportrace.pe',
       'Delegación titular de Responsable QA (RC.4 separación de funciones)',
       1,
       CURRENT_TIMESTAMP(6)
FROM users u
JOIN permissions p ON p.codigo IN ('DOCUMENT_ANNUL', 'COLD_CHAIN_QA_EVALUATE')
WHERE u.email = 'qa@exportrace.pe'
  AND NOT EXISTS (
      SELECT 1 FROM user_permissions up
      WHERE up.user_id = u.id AND up.permission_id = p.id
  );
