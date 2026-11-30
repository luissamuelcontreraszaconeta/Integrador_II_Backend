# Guía de Migración y Despliegue: SQLite (`exportrace.db`) → MySQL 8.0+

## 1. Resumen Arquitectónico

### Arquitectura Anterior (Monomotor SQLite Local/Embebido)
```text
Frontend (React + Vite en Render Static Site)
  └──► Backend (Spring Boot 3.2.5 / Java 21 en Render Web Service)
         └──► SQLite embebido en archivo local (exportrace.db)
                - Dialect: org.hibernate.community.dialect.SQLiteDialect
                - Concurrencia: Bloqueo a nivel de archivo (PRAGMA journal_mode=WAL, busy_timeout=10000)
                - Riesgo en nube: Disco efímero en contenedores y bloqueo de escritura concurrente (SQLITE_BUSY)
```

### Arquitectura Nueva (MySQL 8.0+ Independiente)
```text
Frontend (React + Vite en Render Static Site)
  └──► Backend (Spring Boot 3.2.5 / Java 21 en Render Web Service)
         └──► Instancia MySQL 8.0+ Independiente (InnoDB / utf8mb4_unicode_ci)
                - Driver oficial: com.mysql:mysql-connector-j
                - Dialect oficial: org.hibernate.dialect.MySQLDialect
                - Esquema validado: spring.jpa.hibernate.ddl-auto=validate
                - Concurrencia real: Row-level locking en InnoDB + Optimistic Locking (@Version)
                - Seguridad: MySQL NUNCA se expone al Frontend; toda conexión ocurre exclusivamente desde el Backend vía DB_URL, DB_USERNAME y DB_PASSWORD.
```

---

## 2. Fase DB-0: Backup Obligatorio de `exportrace.db`

Antes de ejecutar cualquier operación de migración o cambio de entorno:

1. **Conservar intacto** el archivo original `exportrace.db` en la raíz del backend.
2. Crear una copia de respaldo verificada con suma SHA-256:
   ```powershell
   Copy-Item -Path "exportrace.db" -Destination "exportrace.db.pre_mysql_backup" -Force
   Get-FileHash "exportrace.db", "exportrace.db.pre_mysql_backup" -Algorithm SHA256
   ```
3. La herramienta de migración (`SqliteToMysqlMigrationTool` y `03_migrate_sqlite_to_mysql.py`) abre `exportrace.db` estrictamente en modo **solo lectura** (`open_mode=1` / `?mode=ro`), garantizando que la base SQLite original jamás sea alterada ni eliminada.

---

## 3. Creación de la Base de Datos MySQL 8.0+

En la instancia MySQL 8.0+ destino (local, staging o proveedor cloud gestionado como Aiven / Railway / AWS RDS / Cloud SQL):

```sql
CREATE DATABASE IF NOT EXISTS `exportrace_db`
  CHARACTER SET utf8mb4
  COLLATE utf8mb4_unicode_ci;

CREATE USER IF NOT EXISTS 'exportrace_user'@'%' IDENTIFIED BY '<DB_PASSWORD_SEGURO>';
GRANT ALL PRIVILEGES ON `exportrace_db`.* TO 'exportrace_user'@'%';
FLUSH PRIVILEGES;
```

---

## 4. Aplicación del Esquema y Datos de Referencia

### 4.1. Esquema Canónico (`01_schema_mysql.sql`)
Crea las **23 tablas reales** del dominio ExporTrace con `ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci`, claves primarias `BIGINT AUTO_INCREMENT` (y `VARCHAR(64)` / clave compuesta donde corresponde), claves foráneas explícitas, restricciones `UNIQUE`, índices de consulta y columnas `@Version`:

```bash
mysql -h <MYSQL_HOST> -P <MYSQL_PORT> -u <DB_USERNAME> -p exportrace_db < database/mysql/01_schema_mysql.sql
```

### 4.2. Datos de Referencia Idempotentes (`02_reference_data.sql`)
Solo para inicializar una base limpia únicamente con catálogos base (10 módulos, 6 roles, 23 permisos, 63 relaciones `role_permissions`, 6 políticas de sesión y 4 productos base):

```bash
mysql -h <MYSQL_HOST> -P <MYSQL_PORT> -u <DB_USERNAME> -p exportrace_db < database/mysql/02_reference_data.sql
```

---

## 5. Procedimiento de Migración Completa de Datos (`SQLite` → `MySQL 8.0+`)

Para migrar el **100% de los datos existentes** en `exportrace.db` (incluyendo usuarios, lotes, historial de lotes, inspecciones QA, cadena de frío, documentos, certificado sanitario SANIPES, notificaciones, sesiones, bitácora de auditoría, incidencias `INC-*`, solicitudes `SR-*`, comentarios públicos de Jira, `correlationId`, `jiraIssueKey` `EXT-*` y `qrToken` UUID v4):

### Opción A — Herramienta Java Controlada (`SqliteToMysqlMigrationTool`)
Ejecuta la creación de esquema, migración transaccional en orden topológico de las 23 tablas, conversión de timestamps epoch de SQLite a `DATETIME(6)` / `DATE` (`America/Lima`), ajuste de `AUTO_INCREMENT = MAX(id) + 1` y validación integral automática:

```bash
mvn test-compile exec:java \
  -Dexec.mainClass="com.exportrace.migration.SqliteToMysqlMigrationTool" \
  -Dexec.args="--sqlite=exportrace.db --mysql-url=jdbc:mysql://localhost:3307/exportrace_db?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=America/Lima&characterEncoding=UTF-8 --mysql-user=root --mysql-password=exportrace_root_2026 --schema-sql=database/mysql/01_schema_mysql.sql"
```

### Opción B — Script Python Generador + Volcado SQL Transaccional (`03_migrate_sqlite_to_mysql.py`)
```bash
python database/mysql/03_migrate_sqlite_to_mysql.py \
  --sqlite exportrace.db \
  --output-sql database/mysql/03_migrated_data_snapshot.sql

mysql -h <MYSQL_HOST> -P <MYSQL_PORT> -u <DB_USERNAME> -p exportrace_db < database/mysql/01_schema_mysql.sql
mysql -h <MYSQL_HOST> -P <MYSQL_PORT> -u <DB_USERNAME> -p exportrace_db < database/mysql/03_migrated_data_snapshot.sql
```

---

## 6. Validación Post-Migración (`04_validation.sql`)

Ejecutar el script de auditoría y validación sobre MySQL:

```bash
mysql -h <MYSQL_HOST> -P <MYSQL_PORT> -u <DB_USERNAME> -p exportrace_db < database/mysql/04_validation.sql
```

Comprueba:
1. Conteo exacto de filas en las 23 tablas (`SQLite rows == MySQL rows`).
2. `0` claves foráneas huérfanas en las 23 relaciones padre-hijo.
3. `0` duplicados en restricciones `UNIQUE` (`email`, `codigo`, `qr_token`, `code`, `correlation_id`, `jira_comment_id`).
4. Preservación intacta de `EXP-2026-001`, `INC-2026-000001` (`EXT-1`) y `SR-2026-000001..000006` (`EXT-5`, `EXT-7..EXT-11`).

---

## 7. Variables de Entorno Requeridas en Render (`exportrace-backend`)

Configurar en el panel de **Environment Variables** del servicio backend en Render:

| Variable | Valor / Formato | Descripción |
| :--- | :--- | :--- |
| `DB_URL` | `jdbc:mysql://<HOST>:<PORT>/exportrace_db?useSSL=true&requireSSL=true&serverTimezone=America/Lima&characterEncoding=UTF-8` | JDBC URL hacia la instancia MySQL 8.0+ independiente |
| `DB_USERNAME` | `<usuario_mysql>` | Usuario de base de datos MySQL |
| `DB_PASSWORD` | `<password_mysql>` | Contraseña secreta de MySQL (nunca hardcodeada en código) |
| `DB_DDL_AUTO` | `validate` | Validación estricta de esquema por Hibernate sin destruir ni recrear tablas |
| `DB_DRIVER_CLASS_NAME` | `com.mysql.cj.jdbc.Driver` | Driver oficial MySQL Connector/J (valor por defecto) |
| `DB_DIALECT` | `org.hibernate.dialect.MySQLDialect` | Dialecto oficial MySQL 8+ en Hibernate 6 (valor por defecto) |

*(Las variables existentes `JWT_SECRET`, `JIRA_*`, `MONITORING_TOKEN` y `CORS_ALLOWED_ORIGINS` se mantienen sin cambios).*

---

## 8. Verificación de Health Check Post-Cutover

Una vez iniciado el backend conectado a MySQL:

1. **Health Check Técnico Render / Actuator**:
   ```bash
   curl -i https://exportrace-backend.onrender.com/actuator/health
   # Respuesta esperada: HTTP 200 OK -> {"status":"UP"}
   ```
2. **Health Check API ExporTrace**:
   ```bash
   curl -i https://exportrace-backend.onrender.com/api/health
   # Respuesta esperada: HTTP 200 OK -> {"status":"UP","database":"MySQL (8.0.x)","system":"ExporTrace Spring Boot REST API",...}
   ```

---

## 9. Plan de Rollback Inmediato (Fase DB-12)

Si durante la ventana de cutover hacia MySQL se presentara una contingencia de conectividad externa con el proveedor MySQL:

1. **Base SQLite original intacta**: `exportrace.db` no ha sido eliminada ni modificada.
2. **Tag de versión previo intacto**: `v1.0.0-rc.1` (`1b82c78` en Backend / `e46c542` en Frontend).
3. **Rollback instantáneo por configuración (sin recompilar)**:
   - Activar el perfil `sqlite` en variables de entorno:
     ```properties
     SPRING_PROFILES_ACTIVE=sqlite
     SPRING_DATASOURCE_URL=jdbc:sqlite:exportrace.db
     ```
   - O definir explícitamente:
     ```properties
     DB_URL=jdbc:sqlite:exportrace.db
     DB_DRIVER_CLASS_NAME=org.sqlite.JDBC
     DB_DIALECT=org.hibernate.community.dialect.SQLiteDialect
     DB_DDL_AUTO=update
     ```
4. **Rollback por código (Git tag)**:
   ```bash
   git checkout v1.0.0-rc.1
   ```

---

## 10. Estado Consolidado de Cierre de Migración MySQL 8.0.46 (`v1.0.0-rc.2`)

| Componente | Estado | Detalle |
| :--- | :--- | :--- |
| **Suite Automatizada Local y CI** | **APROBADO (`177/177`)** | `177` pruebas aprobadas en Maven (`MySQL 8`, `PostgreSQL 16` y `SQLite`), `18` escenarios `INC-RBAC`, controles `BR-01..BR-06` y build `Vite` limpio. |
| **Migración Remota SmarterASP.NET (`db_ad18ce_exportracebd`)** | **COMPLETADA (`PASS`)** | Motor `MySQL 8.0.46`, conexión `TLSv1.3` (`TLS_AES_256_GCM_SHA384`), scripts `07 v2` (`PASS_READY_TO_COMMIT`, exit `0`), `08 v2` (`PASS_READY_TO_COMMIT`, exit `0`) y `03 v2` (`PASS`): `23` tablas `InnoDB`, `23` PK, `23` FK (`0` huérfanos), `18` UNIQUE (`0` duplicados), **`237` registros totales**, `65` asignaciones RBAC (`SUPERADMIN=23`, `ADMINISTRADOR=16`, `GERENCIA=8`, `LOGISTICA=8`, `QA=6`, `PRODUCCION=4`), `3` incidencias (`EXT-1=IN_PROGRESS`, `EXT-14=RESOLVED`, `EXT-19=REPORTED`), `13` solicitudes, `2` comentarios públicos, `66` logs de auditoría y `6` sesiones `REVOKED` (`0` activas heredadas). |
| **Despliegue en Render (`main`)** | **PENDIENTE** | Pendiente de merge de los Pull Requests `release/v1.0.0-rc.2` → `main` tras validación de GitHub Actions CI. |
| **Validación Funcional Cloud Post-Deploy** | **PENDIENTE** | Pendiente de ejecución sobre Render conectado a SmarterASP.NET una vez desplegado `v1.0.0-rc.2`. |
