# Guía Paso a Paso de Importación Manual en SmarterASP.NET (phpMyAdmin)

## 1. Datos Confirmados de la Instancia MySQL 8.x

| Parámetro | Valor |
| :--- | :--- |
| **Proveedor** | SmarterASP.NET |
| **Servidor (Host)** | `mysql5049.site4now.net` |
| **Puerto** | `3306` |
| **Base de Datos** | `db_ad18ce_exportracebd` |
| **Usuario** | `ad18ce_exportracebd` |
| **Motor** | MySQL 8.x (`ENGINE=InnoDB`, `utf8mb4_unicode_ci`) |
| **Capacidad** | `1000 MB` |
| **Administración** | phpMyAdmin |

---

## 2. Archivos Preparados en `database/mysql/smarterasp/`

1. **`01_schema_smarterasp.sql`** (`24.6 KB`):
   - Crea las **23 tablas reales** del dominio ExporTrace con `CREATE TABLE IF NOT EXISTS`, `ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci`.
   - Define todas las claves primarias (`BIGINT AUTO_INCREMENT`, UUID en `user_sessions` y clave compuesta en `role_permissions`), las 22 claves foráneas (`FOREIGN KEY`), las restricciones `UNIQUE`, índices de rendimiento y columnas `@Version`.
   - **100% compatible con phpMyAdmin en hosting compartido**: sin `CREATE DATABASE`, sin `USE exportrace_db`, sin `DROP DATABASE`, sin `DROP TABLE`, sin `SET GLOBAL` ni `GRANT`.

2. **`02_data_smarterasp.sql`** (`89.8 KB`, *excluido de Git por protección de datos BR-05*):
   - Carga los **225 registros totales** del snapshot base extraídos de `exportrace.db` en orden topológico estricto de claves foráneas y ajusta las 21 secuencias `AUTO_INCREMENT`.
   - **Nota sobre no duplicación**: Este script **YA INCLUYE** los datos de referencia (`modules`, `roles`, `permissions`, `role_permissions`, `session_policies`, `products`) junto con los datos transaccionales (`users`, `user_module_access`, `user_sessions`, `lots`, `lot_histories`, `quality_inspections`, `cold_chain_records`, `documents`, `sanitary_certifications`, `notifications`, `incident_reports`, `service_requests`, `service_request_comments`, `audit_logs`). **NO importar `02_reference_data.sql` por separado**.

3. **`07_fix_inc_bug_01_admin_rbac_smarterasp.sql`** (`3.8 KB`):
   - Script aditivo, idempotente y reversible que agrega los permisos `USERS_RESET_PASSWORD` y `ROLES_MANAGE` al rol `ADMINISTRADOR` en `role_permissions` (pasando de `14` a `16` permisos para `ADMINISTRADOR`, y de `63` a `65` filas en `role_permissions`).

4. **`08_reconcile_render_post_ext11_smarterasp.sql`** (`13.8 KB`, *excluido de Git por protección de datos BR-05*):
   - Script aditivo, transaccional e idempotente que concilia los tickets emitidos hacia Jira Service Management (`EXT-6`, `EXT-12`, `EXT-13`, `EXT-14`, `EXT-15`, `EXT-16`, `EXT-17`, `EXT-18`, `EXT-19`), el comentario público `10000` de `EXT-6` y actualiza los estados sincronizados de `EXT-1`, `EXT-5`, `EXT-8` y `EXT-10`, llevando el total de la base de `225` (o `227` tras `07`) a **`237` registros**.

5. **`03_validation_smarterasp_v2.sql`** (`22.1 KB`):
   - Script de validación **100% de solo lectura (`SELECT`)** que corrige el error `#1109 - Tabla desconocida 'MODULES' en information_schema` mediante `USE db_ad18ce_exportracebd;` y nombres completamente cualificados (`` `db_ad18ce_exportracebd`.`<tabla>` ``) en todas las tablas funcionales, reservando `information_schema` exclusivamente para metadatos. Reconoce tanto el conteo base (`225`) como el conteo post-conciliación `07 + 08` (`237`).
   - *(El archivo previo `03_validation_smarterasp.sql` también fue actualizado para reconocer ambos conteos).*

---

## 3. Orden Exacto de Importación en phpMyAdmin

> **IMPORTANTE ANTES DE EMPEZAR**:
> En el panel izquierdo de phpMyAdmin, hacer clic sobre la base de datos **`db_ad18ce_exportracebd`** para que quede seleccionada como base activa en la barra superior (`Servidor: mysql5049.site4now.net » Base de datos: db_ad18ce_exportracebd`).

### Paso 1 — Importar el Esquema (`01_schema_smarterasp.sql`)
1. Con `db_ad18ce_exportracebd` seleccionada, ir a la pestaña **Importar** (*Import*).
2. En **Archivo a importar**, seleccionar `database/mysql/smarterasp/01_schema_smarterasp.sql`.
3. Verificar opciones:
   - **Conjunto de caracteres del archivo**: `utf-8`
   - **Formato**: `SQL`
   - **Habilitar la revisión de las claves foráneas** (*Enable foreign key checks*): puede dejarse marcado (el propio script gestiona `SET FOREIGN_KEY_CHECKS = 0` y `= 1` internamente).
4. Hacer clic en **Importar** / **Continuar** (*Go*).
5. Confirmar en el árbol izquierdo de phpMyAdmin que aparecen las **23 tablas**.

### Paso 2 — Importar los Datos (`02_data_smarterasp.sql`)
1. Manteniendo seleccionada `db_ad18ce_exportracebd`, volver a la pestaña **Importar** (*Import*).
2. Seleccionar el archivo `database/mysql/smarterasp/02_data_smarterasp.sql`.
3. Verificar **Conjunto de caracteres del archivo**: `utf-8` y **Formato**: `SQL`.
4. Hacer clic en **Importar** / **Continuar** (*Go*).
5. Confirmar que la importación finaliza con mensaje verde de éxito (`215` filas insertadas y secuencias `AUTO_INCREMENT` ajustadas).

### Paso 3 — Ejecutar la Validación (`03_validation_smarterasp_v2.sql`)
1. Abrir la pestaña **SQL** (o **Importar**) en phpMyAdmin y ejecutar `database/mysql/smarterasp/03_validation_smarterasp_v2.sql`.
2. Como el script incluye `USE db_ad18ce_exportracebd;` y cualifica todas las tablas como `` `db_ad18ce_exportracebd`.`<tabla>` ``, funcionará sin error `#1109` incluso si en el panel izquierdo estaba seleccionado `information_schema` o el servidor raíz.
3. Verificar que:
   - `total_tables_found = 23`, `innodb_tables = 23`, `utf8mb4_unicode_tables = 23` (`status = PASS`).
   - `primary_keys_count = 23`, `foreign_keys_count = 23`, `unique_constraints_count = 18` (`status = PASS`).
   - En la tabla de conteos por tabla, las 23 filas muestran `status = PASS` (`expected_rows = actual_rows`) y en el resumen total `expected_total_rows = 225`, `actual_total_rows = 225` (`status = PASS`).
   - En la tabla de claves foráneas huérfanas, las 23 relaciones muestran `orphan_count = 0` y `status = PASS`.
   - En la tabla de unicidad, las 17 comprobaciones muestran `duplicate_count = 0` y `status = PASS`.
   - Se listan los 6 usuarios con sus roles, el lote `EXP-2026-001` (`qr_token = f47ac10b-58cc-4372-a567-0e02b2c3d479`), la incidencia `INC-2026-000001` (`EXT-1`), las 6 solicitudes `SR-2026-000001..000006` (`EXT-5`, `EXT-7..EXT-11`), el comentario público `10001` y el resumen de los 66 eventos de `audit_logs`.

---

## 4. Alcance y Limitación de la Fuente de Datos del Snapshot

- **Fuente del snapshot (`02_data_smarterasp.sql`)**: Generado a partir de la base SQLite local validada (`exportrace.db`, `299,008 bytes`, última modificación `2026-11-18 23:28:02 -05:00`), la cual contiene todos los usuarios, roles, permisos, lote `EXP-2026-001`, trazabilidad QA/Frío/SANIPES y los tickets reales creados y sincronizados con Jira Service Management Cloud (`EXT-1`, `EXT-5`, `EXT-7`, `EXT-8`, `EXT-9`, `EXT-10`, `EXT-11` y el comentario público `10001`).
- **Limitación respecto a datos efímeros creados en Render**: Dado que el contenedor previo en Render operaba con un archivo SQLite local dentro del sistema de archivos del contenedor, cualquier registro de prueba adicional que se hubiera creado directamente en la instancia efímera de Render después del último commit no forma parte del archivo local `exportrace.db`. Si existieran registros adicionales en Render que se deseen conservar, se debe descargar o exportar primero ese archivo SQLite o regenerar `02_data_smarterasp.sql` con `python database/mysql/03_migrate_sqlite_to_mysql.py --sqlite <ruta_db_render> --output-sql database/mysql/smarterasp/02_data_smarterasp.sql`.

---

## 5. Variables de Entorno Exactas para Render (`exportrace-backend`) — Configuración TLS Segura

Para garantizar que la conexión desde Render hacia `mysql5049.site4now.net` **nunca** degrade silenciosamente a texto plano ni permita interceptación de clave pública RSA:

1. **Prioridad 1 — TLS con Verificación Completa de Identidad y Cadena de Confianza (`sslMode=VERIFY_IDENTITY`)**:
   - Exige cifrado TLS obligatorio, valida la cadena del certificado contra el truststore CA de Java 21 (o un truststore personalizado con el CA de `site4now.net`) y verifica que el Subject/SAN del certificado coincida con `mysql5049.site4now.net`.
   - No requiere `allowPublicKeyRetrieval=true` porque el intercambio de contraseña en `caching_sha2_password` es seguro automáticamente sobre un canal TLS activo.

| Variable | Valor Exacto (`VERIFY_IDENTITY`) |
| :--- | :--- |
| `DB_URL` | `jdbc:mysql://mysql5049.site4now.net:3306/db_ad18ce_exportracebd?sslMode=VERIFY_IDENTITY&enabledTLSProtocols=TLSv1.2,TLSv1.3&serverTimezone=America/Lima&characterEncoding=UTF-8&connectionTimeZone=America/Lima&preserveInstants=true` |
| `DB_USERNAME` | `ad18ce_exportracebd` |
| `DB_PASSWORD` | `<TU_PASSWORD_MYSQL_SMARTERASP>` |
| `DB_DDL_AUTO` | `validate` |
| `DB_DRIVER_CLASS_NAME` | `com.mysql.cj.jdbc.Driver` |
| `DB_DIALECT` | `org.hibernate.dialect.MySQLDialect` |

2. **Hallazgo Real del Sondeo TLS en `mysql5049.site4now.net:3306` y Ticket de Soporte Pendiente (`BR-06`)**:
   - El sondeo directo del protocolo MySQL SSLRequest (`MysqlRemoteConnectionCheck --probe-only`) demostró que `mysql5049.site4now.net:3306` presenta actualmente un certificado autogenerado por el motor MySQL (`Subject: CN=MySQL_Server_8.0.21_Auto_Generated_Server_Certificate`, emitido por `CN=MySQL_Server_8.0.21_Auto_Generated_CA_Certificate`) y **sin extensión `SubjectAlternativeName` (SAN)** (no un certificado comercial para `*.smarterasp.net`).
   - Por esta razón:
     - `sslMode=VERIFY_IDENTITY` se mantiene como **modo seguro predeterminado** en el código y plantillas del repositorio.
     - Si se utiliza `sslMode=VERIFY_CA`, se requiere anclar la CA autogenerada del servidor en un truststore PKCS12 (`trustCertificateKeyStoreUrl`), lo cual valida la firma de la CA pero **no** valida el hostname SAN.
     - Si se utiliza temporalmente `sslMode=REQUIRED`, el canal JDBC se cifra con TLS (`TLSv1.2` / `TLSv1.3`), pero **NO verifica la identidad X.509 del servidor**. El ticket con el soporte técnico de SmarterASP.NET permanece pendiente para la instalación de un certificado X.509 con SAN válido para `mysql5049.site4now.net`.

---

## 6. Estado Real Confirmado de la Migración Remota y Publicación Controlada (`v1.0.0-rc.2`)

### 6.1. Diferenciación Clara del Estado por Entorno

| Fase / Entorno | Estado Actual | Evidencia / Alcance |
| :--- | :--- | :--- |
| **1. Pruebas Locales y Compilación** | **COMPLETADO (`PASS`)** | Backend: `177/177` pruebas automatizadas aprobadas (`mvn clean test package`), incluyendo `18` escenarios `INC-RBAC`, seguridad `BR-01` y pruebas transaccionales `v2` de los scripts `07`, `08` y `03`. Frontend: `tsc -b && vite build` exitoso (`0` errores). |
| **2. Migración Remota MySQL 8.0.46 (SmarterASP.NET)** | **COMPLETADO (`PASS`)** | Ejecutada exitosamente mediante MySQL CLI en Docker contra `db_ad18ce_exportracebd` (`mysql5049.site4now.net:3306`) sobre conexión cifrada **`TLSv1.3`** (`TLS_AES_256_GCM_SHA384`). Respaldo previo generado (`ExporTrace_MySQL_Pre_RC2_2026-11-30.sql`). |
| **3. Despliegue en Render (`exportrace-backend` / `exportrace-frontend`)** | **PENDIENTE** | Variables de entorno MySQL guardadas en Render mediante *Save only*. **No** se ha ejecutado aún el despliegue a producción; el servicio público actual en Render continúa respondiendo temporalmente con el release previo hasta la aprobación y merge a `main`. |
| **4. Validación Funcional en Nube (Render + SmarterASP.NET + Jira Cloud)** | **PENDIENTE** | Pendiente de ejecutar inmediatamente después del merge de los Pull Requests `release/v1.0.0-rc.2` → `main` y del redespliegue controlado en Render. |

### 6.2. Resultados Reales Confirmados en `db_ad18ce_exportracebd` (MySQL 8.0.46)

- **Transporte y Cifrado Confirmado**: `TLSv1.3` con suite `TLS_AES_256_GCM_SHA384`.
- **Ejecución de `07_fix_inc_bug_01_admin_rbac_smarterasp.sql` (v2)**:
  - Precondiciones: `PASS`
  - Postcondiciones: `PASS_READY_TO_COMMIT`
  - Código de salida: `0`
- **Ejecución de `08_reconcile_render_post_ext11_smarterasp.sql` (v2)**:
  - Precondiciones: `PASS` (`0` conflictos)
  - Postcondiciones: `PASS_READY_TO_COMMIT`
  - Código de salida: `0`
- **Ejecución de `03_validation_smarterasp_v2.sql`**:
  - **Tablas y Motor**: `23/23` tablas `InnoDB` con colación `utf8mb4_unicode_ci`.
  - **Restricciones**: `23` claves primarias (`PK`), `23` claves foráneas (`FK`, `0` huérfanos) y `18` restricciones `UNIQUE` (`0` duplicados).
  - **Conteo Total Confirmado**: **`237` registros totales**.
  - **Matriz RBAC Confirmada (`23` permisos en catálogo / `65` asignaciones en `role_permissions`)**:
    - `SUPERADMIN`: `23` permisos (+ autoridad `ROLE_SUPERADMIN` / `SUPERADMIN_ACCESS` en runtime).
    - `ADMINISTRADOR`: `16` permisos (incluye `USERS_RESET_PASSWORD` y `ROLES_MANAGE`).
    - `GERENCIA`: `8` permisos (`LOTS_VIEW`, `QUALITY_VIEW`, `COLD_CHAIN_VIEW`, `LOGISTICS_VIEW`, `CERTIFICATION_VIEW`, `DISPATCH_VIEW`, `EXECUTIVE_DASHBOARD_VIEW`, `AUDIT_VIEW`).
    - `LOGISTICA`: `8` permisos.
    - `QA`: `6` permisos.
    - `PRODUCCION`: `4` permisos.
  - **Incidencias (`incident_reports` = `3` registros)**:
    - `INC-2026-000001` (`EXT-1`) → `IN_PROGRESS`
    - `INC-2026-000002` (`EXT-14`) → `RESOLVED`
    - `INC-2026-000003` (`EXT-19`) → `REPORTED`
  - **Solicitudes de Servicio (`service_requests` = `13` registros)**: `SR-2026-000001` a `SR-2026-000013` (`EXT-5` a `EXT-13`, `EXT-15` a `EXT-18`).
  - **Comentarios Públicos Jira (`service_request_comments` = `2` registros)**: `jira_comment_id` `10000` (`EXT-6`) y `10001` (`EXT-5`).
  - **Auditoría (`audit_logs` = `66` registros)**: Intactos, sin fabricación de eventos históricos.
  - **Sesiones (`user_sessions` = `6` registros)**: `6` sesiones en estado `REVOKED` y **`0` sesiones históricas `ACTIVE`**.
