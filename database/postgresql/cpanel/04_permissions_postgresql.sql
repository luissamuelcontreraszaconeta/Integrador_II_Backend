-- ============================================================================
-- EXPORTRACE - FASE PG-03: PERMISOS MÍNIMOS (PRINCIPIO DE PRIVILEGIO MÍNIMO)
-- Archivo: database/postgresql/cpanel/04_permissions_postgresql.sql
-- Base de datos prevista en cPanel: ecorescateprueba_exportrace_pg
-- Usuario previsto en cPanel: ecorescateprueba_exportrace_pg
--
-- DIFERENCIACIÓN DE ROLES EN CPANEL:
-- 1. Usuario Propietario / Administrador del Esquema (cPanel Databases Wizard):
--    En hosting compartido cPanel, los usuarios de base de datos se crean desde
--    "cPanel -> PostgreSQL Databases" (con el prefijo `ecorescateprueba_`) y NO
--    mediante `CREATE ROLE` en SQL (ya que el usuario de cPanel no tiene atributo
--    SUPERUSER ni CREATEROLE).
--    Este usuario propietario ejecuta `01_schema_postgresql.sql` y `02_data_postgresql.sql`.
--
-- 2. Usuario de Ejecución del Backend Spring Boot (`ddl-auto=validate`):
--    En producción, el backend Spring Boot con `spring.jpa.hibernate.ddl-auto=validate`
--    solo necesita permisos DML sobre las 23 tablas (`SELECT, INSERT, UPDATE, DELETE`)
--    y permisos de uso/actualización sobre las 21 secuencias IDENTITY (`USAGE, SELECT, UPDATE`),
--    sin necesidad de ejecutar `DROP`, `TRUNCATE` o `ALTER` en tiempo de ejecución.
--
--    - ESCENARIO A (Usuario único en cPanel): Si en cPanel se utiliza el usuario
--      `ecorescateprueba_exportrace_pg` tanto para crear las tablas como para
--      conectar Spring Boot, este script asegura explícitamente los permisos
--      sobre todas las tablas y secuencias del esquema `public`.
--    - ESCENARIO B (Dos usuarios en cPanel): Si en "cPanel -> PostgreSQL Databases"
--      se crea un segundo usuario dedicado exclusivamente al runtime del backend
--      (por ejemplo `ecorescateprueba_app_runtime`), reemplace el identificador
--      en las sentencias GRANT inferiores para que dicho usuario tenga únicamente
--      DML + secuencias, sin ser propietario (DDL) de las tablas.
-- ============================================================================

SET client_encoding = 'UTF8';
SET search_path TO public;

-- 1. Revocar permisos públicos innecesarios sobre el esquema public (Hardening)
REVOKE CREATE ON SCHEMA public FROM PUBLIC;

-- 2. Otorgar acceso de uso al esquema public para el usuario de aplicación
GRANT USAGE ON SCHEMA public TO ecorescateprueba_exportrace_pg;

-- 3. Otorgar permisos DML estrictos sobre las 23 tablas existentes del esquema public
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO ecorescateprueba_exportrace_pg;

-- 4. Otorgar permisos sobre las 21 secuencias IDENTITY para generación de nuevos IDs
GRANT USAGE, SELECT, UPDATE ON ALL SEQUENCES IN SCHEMA public TO ecorescateprueba_exportrace_pg;

-- 5. Garantizar permisos predeterminados para futuros objetos creados por el propietario
ALTER DEFAULT PRIVILEGES IN SCHEMA public
    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO ecorescateprueba_exportrace_pg;

ALTER DEFAULT PRIVILEGES IN SCHEMA public
    GRANT USAGE, SELECT, UPDATE ON SEQUENCES TO ecorescateprueba_exportrace_pg;

-- 6. Verificación de solo lectura de privilegios asignados sobre las 23 tablas
SELECT
    grantee,
    table_schema,
    table_name,
    string_agg(privilege_type, ', ' ORDER BY privilege_type) AS granted_privileges
FROM information_schema.role_table_grants
WHERE table_schema = 'public'
  AND grantee = 'ecorescateprueba_exportrace_pg'
GROUP BY grantee, table_schema, table_name
ORDER BY table_name;
