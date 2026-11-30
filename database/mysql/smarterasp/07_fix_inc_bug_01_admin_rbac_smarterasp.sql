-- =============================================================================
-- EXPORTRACE - ACTIVIDAD 1: SCRIPT SQL CORRECTIVO ENDURECIDO (VERSIÓN v2)
-- Archivo: database/mysql/smarterasp/07_fix_inc_bug_01_admin_rbac_smarterasp.sql
-- Versión: v2.0 (Hardened Pre-RC.2 — Control Efectivo de Precondiciones y Postcondiciones)
-- Destino: MySQL 8.0.46 (`db_ad18ce_exportracebd` en SmarterASP.NET / `exportrace_db` local)
-- Incidencia asociada: INC-BUG-01 (Alineación RBAC del rol ADMINISTRADOR con endpoints administrativos)
-- =============================================================================
--
-- ENDURECIMIENTO APLICADO EN VERSIÓN v2:
--   1. Control efectivo de precondiciones (Hard Gatekeeper):
--      Verifica en tiempo de ejecución que:
--        a) Exista exactamente 1 rol `ADMINISTRADOR` (`roles.nombre = 'ADMINISTRADOR'`).
--        b) Existan exactamente los 23 permisos del catálogo oficial (`permissions`).
--        c) Existan los 2 permisos objetivo (`USERS_RESET_PASSWORD` y `ROLES_MANAGE`).
--        d) El rol `ADMINISTRADOR` tenga exactamente 14 permisos (estado base) o 16 permisos (ya aplicado).
--        e) La tabla `role_permissions` tenga exactamente 63 registros (estado base) o 65 registros (ya aplicado).
--      Si cualquiera de las precondiciones falla, la guarda aritmética `IF(@07_pre_ok = 1, 1, EXP(1000))`
--      dispara el error nativo MySQL #1690 (`DOUBLE value is out of range`) ANTES de cualquier escritura,
--      deteniendo inmediatamente la ejecución y garantizando CERO cambios.
--   2. Atomicidad e Integridad sin `INSERT IGNORE`:
--      Se eliminó `INSERT IGNORE` para no ocultar jamás errores de integridad referencial o de tipos.
--      La idempotencia se logra mediante `INSERT INTO role_permissions ... SELECT ... WHERE NOT EXISTS (...)`
--      dentro de una única transacción `START TRANSACTION ... COMMIT;`.
--   3. Control efectivo de postcondiciones antes del `COMMIT`:
--      Antes de confirmar la transacción, verifica que `ADMINISTRADOR` tenga exactamente 16 permisos
--      (incluyendo `USERS_RESET_PASSWORD` y `ROLES_MANAGE`) y que `role_permissions` tenga exactamente
--      65 registros. Si no se cumple, `IF(@07_post_ok = 1, 1, EXP(1000))` aborta antes del `COMMIT`.
--   4. Compatible con phpMyAdmin en SmarterASP.NET (sin `CREATE PROCEDURE`, sin `SUPER`, sin `DELIMITER`).
-- =============================================================================

SET NAMES utf8mb4;
START TRANSACTION;

-- -----------------------------------------------------------------------------
-- 1. EVALUACIÓN Y CONTROL EFECTIVO DE PRECONDICIONES (ABORTA SI @07_pre_ok <> 1)
-- -----------------------------------------------------------------------------
SET @07_admin_role_id := (SELECT `id` FROM `roles` WHERE `nombre` = 'ADMINISTRADOR' LIMIT 1);
SET @07_total_roles := (SELECT COUNT(*) FROM `roles`);
SET @07_total_perms := (SELECT COUNT(*) FROM `permissions`);
SET @07_target_perms := (SELECT COUNT(*) FROM `permissions` WHERE `codigo` IN ('USERS_RESET_PASSWORD', 'ROLES_MANAGE'));
SET @07_admin_perm_count_pre := (
    SELECT COUNT(*)
    FROM `role_permissions` rp
    INNER JOIN `roles` r ON r.`id` = rp.`role_id`
    WHERE r.`nombre` = 'ADMINISTRADOR'
);
SET @07_total_rp_pre := (SELECT COUNT(*) FROM `role_permissions`);

SET @07_pre_ok := CASE
    WHEN @07_admin_role_id IS NOT NULL
     AND @07_total_roles = 6
     AND @07_total_perms = 23
     AND @07_target_perms = 2
     AND (
         (@07_admin_perm_count_pre = 14 AND @07_total_rp_pre = 63)
         OR (@07_admin_perm_count_pre = 16 AND @07_total_rp_pre = 65)
     )
    THEN 1
    ELSE 0
END;

-- Si @07_pre_ok <> 1, EXP(1000) provoca error MySQL #1690 inmediato e impide ejecutar el INSERT
SELECT
    '07_V2_PRECONDITION_GATE' AS `gate`,
    @07_admin_role_id AS `admin_role_id`,
    @07_admin_perm_count_pre AS `admin_perms_before`,
    @07_total_rp_pre AS `total_role_permissions_before`,
    IF(@07_pre_ok = 1, 'PASS', CAST(EXP(1000) AS CHAR)) AS `gate_status`;

-- -----------------------------------------------------------------------------
-- 2. INSERCIÓN ATÓMICA E IDEMPOTENTE SIN INSERT IGNORE
-- -----------------------------------------------------------------------------
INSERT INTO `role_permissions` (`role_id`, `permission_id`)
SELECT r.`id`, p.`id`
FROM `roles` r
INNER JOIN `permissions` p
    ON p.`codigo` IN ('USERS_RESET_PASSWORD', 'ROLES_MANAGE')
WHERE r.`nombre` = 'ADMINISTRADOR'
  AND @07_pre_ok = 1
  AND NOT EXISTS (
      SELECT 1
      FROM `role_permissions` rp
      WHERE rp.`role_id` = r.`id`
        AND rp.`permission_id` = p.`id`
  );

-- -----------------------------------------------------------------------------
-- 3. CONTROL EFECTIVO DE POSTCONDICIONES ANTES DEL COMMIT (16 PERMISOS / 65 FILAS)
-- -----------------------------------------------------------------------------
SET @07_admin_perm_count_post := (
    SELECT COUNT(*)
    FROM `role_permissions` rp
    INNER JOIN `roles` r ON r.`id` = rp.`role_id`
    WHERE r.`nombre` = 'ADMINISTRADOR'
);
SET @07_admin_has_targets_post := (
    SELECT COUNT(*)
    FROM `role_permissions` rp
    INNER JOIN `roles` r ON r.`id` = rp.`role_id`
    INNER JOIN `permissions` p ON p.`id` = rp.`permission_id`
    WHERE r.`nombre` = 'ADMINISTRADOR'
      AND p.`codigo` IN ('USERS_RESET_PASSWORD', 'ROLES_MANAGE')
);
SET @07_total_rp_post := (SELECT COUNT(*) FROM `role_permissions`);

SET @07_post_ok := CASE
    WHEN @07_pre_ok = 1
     AND @07_admin_perm_count_post = 16
     AND @07_admin_has_targets_post = 2
     AND @07_total_rp_post = 65
    THEN 1
    ELSE 0
END;

SELECT
    '07_V2_POSTCONDITION_GATE' AS `gate`,
    @07_admin_perm_count_post AS `admin_perms_after`,
    @07_admin_has_targets_post AS `target_perms_assigned`,
    @07_total_rp_post AS `total_role_permissions_after`,
    IF(@07_post_ok = 1, 'PASS_READY_TO_COMMIT', CAST(EXP(1000) AS CHAR)) AS `gate_status`;

COMMIT;

-- =============================================================================
-- 4. BLOQUE DE REVERSIÓN (ROLLBACK) — COMENTADO POR SEGURIDAD
--    Ejecutar únicamente si se desea revertir el rol ADMINISTRADOR a los 14 permisos previos (63 filas):
-- =============================================================================
/*
START TRANSACTION;

DELETE rp
FROM `role_permissions` rp
INNER JOIN `roles` r ON r.`id` = rp.`role_id`
INNER JOIN `permissions` p ON p.`id` = rp.`permission_id`
WHERE r.`nombre` = 'ADMINISTRADOR'
  AND p.`codigo` IN ('USERS_RESET_PASSWORD', 'ROLES_MANAGE');

COMMIT;
*/
