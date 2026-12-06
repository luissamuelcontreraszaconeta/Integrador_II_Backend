# ExporTrace — Backend REST API (Spring Boot 3.2.5 / Java 21)

[![ExporTrace CI](https://github.com/luissamuelcontreraszaconeta/Integrador_II_Backend/actions/workflows/ci.yml/badge.svg)](https://github.com/luissamuelcontreraszaconeta/Integrador_II_Backend/actions/workflows/ci.yml)

---

## 1. Nombre, Descripción y Propósito de ExporTrace

**ExporTrace** es un sistema empresarial de **trazabilidad hidrobiológica y certificación sanitaria de exportación** diseñado para controlar de extremo a extremo el ciclo operativo de lotes de productos hidrobiológicos congelados y frescos (pota, langostino, concha de abanico), desde su recepción y registro en planta de procesamiento hasta su inspección organoléptica de calidad (QA), monitoreo de cadena de frío, gestión documental con integridad criptográfica SHA-256, certificación sanitaria oficial ante **SANIPES**, autorización de despacho internacional y verificación pública mediante código QR.

Además del núcleo de trazabilidad, el backend incorpora:
- **Gobierno de Seguridad RBAC y Sesiones**: Autenticación JWT con sesiones auditadas en base de datos, control granular de 6 roles y 23 permisos (`65` asignaciones iniciales), políticas dinámicas de inactividad/duración por rol, revocación inmediata de sesiones ante cambios de privilegios y prevención estricta contra escalamiento de privilegios (`PRIVILEGE_ESCALATION_BLOCKED`).
- **Mesa de Ayuda ITIL v4 e Integración con Jira Service Management Cloud**: Gestión de incidencias manuales y contextuales (con cálculo determinístico de prioridad `P1`–`P4` y objetivos SLA) y catálogo de 6 solicitudes de servicio (`SR-INF-01` a `SR-INF-04`, `SR-ACC-01`, `SR-ACC-02`) con arquitectura resiliente *Store-and-Forward* y sincronización bidireccional con Jira Service Management.
- **Persistencia Relacional Multi-Perfil (`mysql`, `postgresql`, `sqlite`) y Almacenamiento Persistente S3/R2**: Con **MySQL 8.0.46 (SmarterASP.NET)** como motor objetivo del despliegue principal (`v1.0.0-rc.3`), adaptador de almacenamiento binario dual (`local` para desarrollo/pruebas y `s3` compatible con **Cloudflare R2** para persistencia real en Render), conservando los perfiles de contingencia **PostgreSQL** y desarrollo local/rollback **SQLite**.
- **Cierre UAT `v1.0.0-rc.3` (`BR-UAT-01` a `BR-UAT-07` + `OBS-RC3-01`..`03`)**: Eliminación de temperaturas y documentos sintéticos al registrar lotes, edición controlada con bloqueo optimista (`@Version`) y precisión decimal en pesos (`kg`/`TN`), anulación lógica auditada (`POST /api/lots/{id}/cancel`, con bloqueo estricto de `REJECTED -> CANCELLED` para todos los roles), descarga binaria segura y verificación real de disponibilidad/integridad SHA-256 (`GET /api/documents/{id}/download` y `GET /api/documents/{id}/verify`), regla documental obligatoria P0 (`OBS-RC3-02` Opción A: exige versiones activas, físicamente disponibles e íntegras de `DECLARACION_JURADA` y `TICKET_PESAJE` tanto al habilitar `READY_FOR_CERTIFICATION` como al solicitar certificación `IN_CERTIFICATION`), validación preventiva de endpoint S3/R2 en arranque (`OBS-RC3-03`), saneamiento de respuestas `500`/`503` con `correlationId` e idempotencia concurrente de incidencias (`X-Idempotency-Key`).

---

## 2. Arquitectura Tecnológica y Diagrama Mermaid

El backend implementa una arquitectura multicapa desacoplada sobre **Spring Boot 3.2.5** y **Java 21**, con filtros de seguridad dedicados para autenticación JWT (`JwtAuthFilter`) y monitoreo Prometheus (`MonitoringTokenAuthFilter`), capa transaccional de servicios con bloqueo optimista (`@Version`) y adaptadores externos hacia Jira Service Management Cloud.

```mermaid
flowchart LR
    subgraph ClientLayer["Capa Cliente & Consumidores"]
        FE["Frontend SPA\n(React 19 + TypeScript + Vite)\nRender Static Site"]
        QR["Consumidor Público QR\n(/verificar/:token)"]
        PROM["Prometheus Scraper\n(Bearer MONITORING_TOKEN)"]
    end

    subgraph BackendLayer["ExporTrace Backend (Spring Boot 3.2.5 / Java 21 — Render Web Service)"]
        SEC["Filtros de Seguridad\nJwtAuthFilter & MonitoringTokenAuthFilter"]
        CTRL["Controladores REST\n(/api/** & /actuator/**)"]
        SVC["Capa de Servicios & RBAC\nTransacciones + Auditoría + ITIL SLA"]
        REPO["Repositorios Spring Data JPA\nHibernate 6.4 (ddl-auto=validate)"]
    end

    subgraph DataLayer["Capa de Persistencia y Almacenamiento"]
        MYSQL[("MySQL 8.0.46 (Principal)\nSmarterASP.NET — InnoDB / utf8mb4\n23 tablas / respaldos 3-2-1")]
        PG[("PostgreSQL 16 (Contingencia)\nPerfil: postgresql")]
        SQLITE[("SQLite 3.45 (Local / Rollback)\nPerfil: sqlite")]
        R2[("Cloudflare R2 / S3\nSTORAGE_PROVIDER=s3\nPDFs, Evidencias QA, Adjuntos")]
        FS["Almacenamiento Local\nSTORAGE_PROVIDER=local\n(./data/uploads — SHA-256)"]
    end

    subgraph ExternalLayer["Integraciones Externas"]
        JIRA["Jira Service Management Cloud\nProyecto EXT (REST API v3 / Service Desk)"]
    end

    FE -->|"HTTPS + JWT Bearer / Refresh Cookie"| SEC
    QR -->|"GET /api/public/traceability/verify/{token}"| SEC
    PROM -->|"GET /actuator/prometheus"| SEC
    SEC --> CTRL --> SVC --> REPO
    REPO -->|"SPRING_PROFILES_ACTIVE=mysql"| MYSQL
    REPO -.->|"SPRING_PROFILES_ACTIVE=postgresql"| PG
    REPO -.->|"SPRING_PROFILES_ACTIVE=sqlite"| SQLITE
    SVC -->|"STORAGE_PROVIDER=s3 (Producción)"| R2
    SVC -.->|"STORAGE_PROVIDER=local (Dev/Test)"| FS
    SVC -->|"Store-and-Forward (Tickets & Adjuntos)"| JIRA
```

---

## 3. Stack Tecnológico y Versiones Reales Verificadas

Todas las versiones han sido verificadas directamente contra [`pom.xml`](./pom.xml) y [`Dockerfile`](./Dockerfile):

| Componente / Dependencia | Artefacto Maven / Imagen | Versión Real | Propósito en ExporTrace |
| :--- | :--- | :--- | :--- |
| **Java JDK / JRE** | `eclipse-temurin:21-jdk-alpine` / `21-jre-alpine` | `21` | Runtime LTS y compilación del backend. |
| **Spring Boot Parent** | `org.springframework.boot:spring-boot-starter-parent` | `3.2.5` | Gestión de dependencias, autoconfiguración y contenedor web Tomcat embebido. |
| **Spring Web & Validation** | `spring-boot-starter-web`, `spring-boot-starter-validation` | `3.2.5` | API REST JSON/Multipart, `RestClient` para Jira y validación Jakarta Bean Validation. |
| **Spring Data JPA / Hibernate** | `spring-boot-starter-data-jpa` (`hibernate-core`) | `3.2.5` (`6.4.4.Final`) | ORM relacional, validación de esquema (`ddl-auto=validate`) y Optimistic Locking (`@Version`). |
| **Spring Security** | `spring-boot-starter-security` | `3.2.5` | Autenticación JWT stateless, `@PreAuthorize`, RBAC granular y hashing `BCrypt`. |
| **MySQL Connector/J** | `com.mysql:mysql-connector-j` | `8.3.0` *(managed by Boot 3.2.5)* | Driver JDBC oficial para el motor principal **MySQL 8.0.46** (`com.mysql.cj.jdbc.Driver`). |
| **PostgreSQL JDBC Driver** | `org.postgresql:postgresql` | `42.7.3` *(managed by Boot 3.2.5)* | Driver JDBC oficial conservado para el perfil de contingencia `postgresql`. |
| **SQLite JDBC & Dialect** | `org.xerial:sqlite-jdbc` + `hibernate-community-dialects` | `3.45.1.0` / `6.4.4.Final` | Driver para perfil local `sqlite` y herramientas de migración en solo lectura. |
| **JJWT (JSON Web Token)** | `io.jsonwebtoken:jjwt-api`, `jjwt-impl`, `jjwt-jackson` | `0.11.5` | Emisión, firma HMAC-SHA256 y validación de tokens de acceso JWT. |
| **AWS SDK v2 S3 (Cloudflare R2)** | `software.amazon.awssdk:s3` | `2.25.60` | Adaptador `S3CompatibleObjectStorageService` para almacenamiento persistente en Cloudflare R2 / S3 (`STORAGE_PROVIDER=s3`). |
| **Spring Boot Actuator & Micrometer** | `spring-boot-starter-actuator`, `micrometer-registry-prometheus` | `3.2.5` / `1.12.5` | Health check (`/actuator/health`) y exportación de métricas (`/actuator/prometheus`). |
| **JUnit 5 & Spring Boot Test** | `spring-boot-starter-test` | `3.2.5` | Suite de `205` pruebas automatizadas (`21` suites: unitarias, MockMvc, concurrencia, S3/R2, regla documental P0 `OBS-RC3-02`, cierre UAT RC.3 e integración). |

---

## 4. Requisitos de Instalación

- **Java JDK 21** (Eclipse Temurin 21 recomendado).
- **Apache Maven 3.9+** (para compilación y ejecución de pruebas).
- **Motor de Base de Datos**:
  - **Modo Producción / Pre-producción (`mysql`)**: Acceso a instancia MySQL 8.0+ (`InnoDB`, `utf8mb4_unicode_ci`).
  - **Modo Contingencia (`postgresql`)**: Instancia PostgreSQL 16+.
  - **Modo Desarrollo Rápido Local (`sqlite`)**: No requiere servidor externo; utiliza un archivo SQLite local.
- **Docker** *(opcional)*: Para construcción de imagen multi-etapa o contenedores locales de prueba (`mysql:8.0`, `postgres:16-alpine`).

---

## 5. Estructura de Directorios

```text
exportrace-ica-backend/
├── .github/workflows/
│   └── ci.yml                                      # Pipeline GitHub Actions (Java 21, MySQL 8, PostgreSQL 16, SQLite, 177 tests)
├── database/
│   ├── mysql/
│   │   ├── 01_schema_mysql.sql                     # Esquema canónico MySQL 8 (23 tablas InnoDB utf8mb4)
│   │   ├── 02_reference_data.sql                   # Datos de referencia idempotentes (módulos, roles, permisos, productos)
│   │   ├── 03_migrate_sqlite_to_mysql.py           # Generador Python de volcado SQL transaccional
│   │   ├── 04_validation.sql                       # Script general de validación post-migración MySQL
│   │   ├── README_MIGRATION_SQLITE_MYSQL.md        # Guía técnica de migración SQLite -> MySQL 8
│   │   └── smarterasp/
│   │       ├── 01_schema_smarterasp.sql            # DDL adaptado para hosting compartido SmarterASP.NET
│   │       ├── 03_validation_smarterasp.sql        # Validación inicial SmarterASP.NET
│   │       ├── 03_validation_smarterasp_v2.sql     # Validación integral v2 (23 tablas, 237 registros, 0 huérfanos, 0 sesiones activas)
│   │       ├── 04_backup_mysql_smarterasp.ps1      # Script PowerShell de respaldo lógico MySQL con SHA-256
│   │       ├── 05_restore_mysql_smarterasp.ps1     # Script PowerShell de restauración controlada MySQL
│   │       ├── 06_export_and_reconcile_render_free.ps1 # Utilidad de conciliación pre-cutover
│   │       ├── 07_fix_inc_bug_01_admin_rbac_smarterasp.sql # Script v2 transaccional e idempotente para RBAC de ADMINISTRADOR (16 permisos)
│   │       └── README_IMPORTACION_SMARTERASP.md    # Guía y acta de resultados reales en SmarterASP.NET (MySQL 8.0.46)
│   └── postgresql/cpanel/                          # Scripts DDL, validación, permisos y backup/restore del perfil PostgreSQL
├── docs/                                           # Documentación arquitectónica, RBAC, ITIL/Jira, seguridad y matrices de validación
├── src/
│   ├── main/
│   │   ├── java/com/exportrace/
│   │   │   ├── config/                             # SecurityConfig, JwtAuthFilter, MonitoringTokenAuthFilter, CorsConfig, DataInitializer
│   │   │   ├── controller/                         # 18 controladores REST (/api/**)
│   │   │   ├── dto/                                # DTOs de entrada/salida y contratos de API
│   │   │   ├── entity/                             # 22 entidades JPA + tabla puente role_permissions (23 tablas relacionales)
│   │   │   ├── exception/                          # GlobalExceptionHandler y respuestas estandarizadas de error
│   │   │   ├── migration/                          # SqliteToMysqlMigrationTool, SqliteToPostgresqlMigrationTool, MysqlRemoteConnectionCheck
│   │   │   ├── repository/                         # 22 repositorios Spring Data JPA
│   │   │   ├── service/                            # Lógica de negocio, RBAC, sesiones, Jira Store-and-Forward, almacenamiento SHA-256
│   │   │   └── util/                               # JwtUtil (HMAC-SHA256)
│   │   └── resources/
│   │       ├── application.properties              # Configuración base común, CORS, JWT, Jira y Actuator/Prometheus
│   │       ├── application-mysql.properties        # Perfil MySQL 8 (SmarterASP.NET — motor objetivo principal)
│   │       ├── application-postgresql.properties   # Perfil PostgreSQL (contingencia)
│   │       └── application-sqlite.properties       # Perfil SQLite (desarrollo local / rollback)
│   └── test/
│       ├── java/com/exportrace/                    # 20 clases de prueba automatizada (177 tests totales)
│       └── resources/application.properties        # Configuración aislada de pruebas (target/exportrace-test.db)
├── .env.example                                    # Plantilla de variables de entorno sin secretos
├── .gitignore                                      # Reglas de exclusión de bases locales, volcados con datos reales y secretos (BR-05)
├── Dockerfile                                      # Build multi-etapa para despliegue en Render
└── pom.xml                                         # Descriptor Maven del proyecto
```

---

## 6. Instalación y Ejecución Local

### 6.1. Clonar y Configurar Variables Locales

```bash
git clone https://github.com/luissamuelcontreraszaconeta/Integrador_II_Backend.git
cd Integrador_II_Backend
cp .env.example .env
```

### 6.2. Ejecución Local con Perfil SQLite (Desarrollo Rápido Autónomo)

```bash
mvn spring-boot:run -Dspring-boot.run.profiles=sqlite
```

### 6.3. Ejecución Local o Conectada a MySQL 8 (`SPRING_PROFILES_ACTIVE=mysql`)

Definir las variables de entorno `SPRING_PROFILES_ACTIVE=mysql`, `DB_URL`, `DB_USERNAME` y `DB_PASSWORD`, y ejecutar:

```bash
mvn clean package -DskipTests
java -jar target/exportrace-ica-backend-1.0.0.jar
```

El servidor quedará disponible en `http://localhost:8080` y el endpoint de verificación `GET http://localhost:8080/api/health` informará el motor activo (`MySQL (8.0.46)`).

---

## 7. Perfiles de Base de Datos: MySQL (Motor Objetivo Principal), PostgreSQL y SQLite

ExporTrace soporta tres perfiles mediante `SPRING_PROFILES_ACTIVE`:

| Perfil Spring | Archivo de Configuración | Rol en la Arquitectura (`v1.0.0-rc.2`) | Driver JDBC y Dialecto Hibernate | `ddl-auto` Predeterminado |
| :--- | :--- | :--- | :--- | :--- |
| **`mysql`** | [`application-mysql.properties`](./src/main/resources/application-mysql.properties) | **Motor objetivo del despliegue principal** en Render conectado a **MySQL 8.0.46** en SmarterASP.NET (`db_ad18ce_exportracebd`). | `com.mysql.cj.jdbc.Driver` / `org.hibernate.dialect.MySQLDialect` | `validate` |
| **`postgresql`** | [`application-postgresql.properties`](./src/main/resources/application-postgresql.properties) | **Plan de contingencia conservado** (compatible con PostgreSQL 16). | `org.postgresql.Driver` / `org.hibernate.dialect.PostgreSQLDialect` | `validate` |
| **`sqlite`** | [`application-sqlite.properties`](./src/main/resources/application-sqlite.properties) | **Desarrollo local autónomo, pruebas unitarias aisladas y rollback inmediato**. *(Dejará de utilizarse en producción)*. | `org.sqlite.JDBC` / `org.hibernate.community.dialect.SQLiteDialect` | `update` |

### Comportamiento Seguro de `DataInitializer` y `DatabaseMigrationConfig`
- Cuando `SPRING_PROFILES_ACTIVE=mysql` (o cuando la URL JDBC es `jdbc:mysql:...`), [`DatabaseMigrationConfig.java`](./src/main/java/com/exportrace/config/DatabaseMigrationConfig.java) detecta el motor MySQL y omite cualquier sentencia `PRAGMA` o `ALTER TABLE` propia de SQLite.
- Con `EXPORTRACE_SEED_DEMO_DATA=false` (valor predeterminado en [`application-mysql.properties`](./src/main/resources/application-mysql.properties)), [`DataInitializer.java`](./src/main/java/com/exportrace/config/DataInitializer.java) verifica que ya existen los `6` roles, `6` usuarios, `23` permisos y `10` módulos migrados, y **no sobrescribe** la matriz RBAC ni inserta registros de demostración.

---

## 8. Variables de Entorno Obligatorias y Opcionales

La plantilla completa se encuentra en [`.env.example`](./.env.example). Todas las variables coinciden con [`application.properties`](./src/main/resources/application.properties) y [`application-mysql.properties`](./src/main/resources/application-mysql.properties):

### 8.1. Variables Obligatorias para Despliegue Principal (`mysql`)

| Variable | Ejemplo (Sin Secretos) | Descripción |
| :--- | :--- | :--- |
| `SPRING_PROFILES_ACTIVE` | `mysql` | Activa el perfil MySQL 8 como motor principal. |
| `DB_URL` | `jdbc:mysql://mysql5049.site4now.net:3306/db_ad18ce_exportracebd?sslMode=REQUIRED&enabledTLSProtocols=TLSv1.2,TLSv1.3&serverTimezone=America/Lima&characterEncoding=UTF-8&connectionTimeZone=America/Lima&preserveInstants=true` | URL JDBC hacia MySQL 8.0.46 en SmarterASP.NET (ver Sección 20 sobre `VERIFY_IDENTITY` vs excepción temporal `REQUIRED`). |
| `DB_USERNAME` | `ad18ce_exportracebd` | Usuario de base de datos MySQL. |
| `DB_PASSWORD` | `REPLACE_WITH_DB_PASSWORD` | Contraseña de la base de datos (gestionada exclusivamente en variables secretas de entorno). |
| `JPA_DDL_AUTO` / `DB_DDL_AUTO` | `validate` | Validación estricta del esquema de 23 tablas por Hibernate sin alterar DDL. |
| `EXPORTRACE_SEED_DEMO_DATA` | `false` | Impide sembrar datos demo sobre la base de datos migrada. |
| `JWT_SECRET` | `9a4f2c8d7b6e5f4a3b2c1d0e9f8a7b6c5d4e3f2a1b0c9d8e7f6a5b4c3d2e1f0` | Clave secreta de al menos 256 bits para firma HMAC-SHA256 de tokens JWT. |
| `CORS_ALLOWED_ORIGINS` | `https://exportrace-frontend.onrender.com,http://localhost:5173` | Lista separada por comas de orígenes Frontend autorizados por CORS. |

### 8.2. Variables de Integración Jira, Monitoreo y Ajuste Operativo (Opcionales / Condicionales)

| Variable | Valor por Defecto | Descripción |
| :--- | :--- | :--- |
| `PORT` | `8080` | Puerto HTTP del contenedor Spring Boot. |
| `JWT_EXPIRATION` | `86400000` | Tiempo de expiración base del JWT en milisegundos. |
| `DB_POOL_MAX_SIZE` | `5` | Tamaño máximo del pool HikariCP (`ExporTraceMysqlHikariPool`) para hosting compartido. |
| `DB_POOL_MIN_IDLE` | `1` | Conexiones mínimas inactivas en HikariCP. |
| `STORAGE_PROVIDER` | `local` | Proveedor de almacenamiento binario: `local` (desarrollo/pruebas) o `s3` (Cloudflare R2 / S3 persistente en Render). |
| `FILE_UPLOAD_DIR` | `data/uploads` | Ruta local para documentos PDF, evidencias fotográficas QA y adjuntos de soporte cuando `STORAGE_PROVIDER=local`. |
| `STORAGE_S3_ENDPOINT` | *(vacío)* | Endpoint S3/R2 (ej. `https://<ACCOUNT_ID>.r2.cloudflarestorage.com`) requerido cuando `STORAGE_PROVIDER=s3`. |
| `STORAGE_S3_BUCKET` | *(vacío)* | Nombre del bucket R2/S3 (ej. `exportrace-uploads`). |
| `STORAGE_S3_REGION` | `auto` | Región S3 (`auto` para Cloudflare R2). |
| `STORAGE_S3_ACCESS_KEY_ID` | *(vacío)* | Access Key ID del token R2/S3 (gestionado como secreto en Render; jamás en Git). |
| `STORAGE_S3_SECRET_ACCESS_KEY` | *(vacío)* | Secret Access Key del token R2/S3 (gestionado como secreto en Render; jamás en Git). |
| `STORAGE_S3_KEY_PREFIX` | `exportrace` | Prefijo lógico de claves dentro del bucket R2/S3. |
| `STORAGE_S3_PATH_STYLE_ACCESS` | `true` | Habilita acceso *path-style* recomendado para endpoints compatibles S3 como Cloudflare R2. |
| `COLD_CHAIN_MAX_READING_AGE_HOURS` | `12` | Antigüedad máxima permitida (horas) de la última lectura térmica para autorizar despacho. |
| `JIRA_ENABLED` | `false` | Habilita (`true`) o deshabilita (`false`) la sincronización en vivo con Jira Service Management Cloud. |
| `JIRA_BASE_URL` | *(vacío)* | URL base de la instancia Atlassian Cloud (ej. `https://utp-team-f25gkbq9.atlassian.net`). |
| `JIRA_SERVICE_DESK_ID` | *(vacío)* | ID del portal de Jira Service Management (ej. `2`). |
| `JIRA_REQUEST_TYPE_ID` | *(vacío)* | Request Type ID predeterminado para incidencias en JSM. |
| `JIRA_ACCOUNT_EMAIL` | *(vacío)* | Correo de la cuenta técnica de integración con Jira Cloud. |
| `JIRA_API_TOKEN` | *(vacío)* | API Token de Atlassian Cloud (solo en variables de entorno del backend; jamás en frontend ni en Git). |
| `JIRA_CORRELATION_FIELD_ID` | *(vacío)* | ID del campo personalizado en Jira para el `correlationId` UUID. |
| `JIRA_SR_INF_01_REQUEST_TYPE_ID` | `10116` | Request Type ID específico para la solicitud `SR-INF-01`. |
| `MONITORING_TOKEN` | *(vacío)* | Token Bearer independiente requerido exclusivamente por `GET /actuator/prometheus`. |

---

## 9. Arquitectura REST API y Documentación de Endpoints Existentes

El backend expone **18 controladores REST** bajo `/api` más los endpoints de observabilidad bajo `/actuator`:

### 9.1. Salud y Observabilidad (`HealthController` y Actuator)

| Método | Endpoint | Autenticación | Descripción |
| :--- | :--- | :--- | :--- |
| `GET` | `/api/health` | Pública | Retorna `status: "UP"`, nombre del sistema, motor y versión real de BD (`MySQL (8.0.46)`) y timestamp. |
| `GET` | `/actuator/health` | Pública | Health check estándar de Spring Boot Actuator (`{"status":"UP"}`). |
| `GET` | `/actuator/prometheus` | `Bearer <MONITORING_TOKEN>` | Métricas Micrometer/Prometheus protegidas por `MonitoringTokenAuthFilter` en tiempo constante. |

### 9.2. Autenticación y Ciclo de Vida de Sesión (`AuthController`)

| Método | Endpoint | Autenticación | Descripción |
| :--- | :--- | :--- | :--- |
| `POST` | `/api/auth/login` | Pública | Autentica credenciales BCrypt, registra sesión en `user_sessions` y emite JWT (con claim `sid`), `refreshToken`, cookie `HttpOnly` y `sessionPolicy` del rol. |
| `POST` | `/api/auth/refresh` | Refresh Token (Body o Cookie) | Renueva el JWT verificando que la sesión siga `ACTIVE` y dentro de los límites de inactividad/duración. Si fue revocada, devuelve `HTTP 401` con `errorCode: "SESSION_REVOKED"`. |
| `POST` | `/api/auth/keep-alive` | JWT Bearer | Actualiza `last_activity_at` de la sesión activa del usuario. |
| `POST` | `/api/auth/logout` | Pública / JWT Bearer | Revoca la sesión en `user_sessions`, limpia la cookie de refresco y registra evento en `audit_logs`. |

### 9.3. Lotes, Productos y Verificación Pública QR (`LotController`, `ProductController`, `PublicTraceabilityController`)

| Método | Endpoint | Autorización | Descripción |
| :--- | :--- | :--- | :--- |
| `GET` | `/api/lots` | `LOTS_VIEW` / `ADMINISTRADOR` / `SUPERADMIN` | Lista todos los lotes registrados con estado e indicadores de trazabilidad. |
| `GET` | `/api/lots/{id}` | `LOTS_VIEW` / `ADMINISTRADOR` / `SUPERADMIN` | Obtiene el detalle completo de un lote por ID. |
| `GET` | `/api/lots/code/{code}` | `LOTS_VIEW` / `ADMINISTRADOR` / `SUPERADMIN` | Busca un lote por su código único (ej. `EXP-2026-001`). |
| `GET` | `/api/lots/qr/{token}` | `LOTS_VIEW` / `ADMINISTRADOR` / `SUPERADMIN` | Consulta interna de lote por `qrToken`. |
| `POST` | `/api/lots` | `LOTS_CREATE` (`PRODUCCION`, `ADMINISTRADOR`, `SUPERADMIN`) | Registra un nuevo lote limpio (sin temperaturas ni documentos sintéticos), genera su `qrToken` UUID v4 y crea el primer hito en `lot_histories`. |
| `PUT` | `/api/lots/{id}` | `LOTS_UPDATE` (`PRODUCCION`, `ADMINISTRADOR`, `SUPERADMIN`) | Actualiza datos permitidos del lote con bloqueo optimista (`@Version`), precisión decimal (`pesoNetoKg` canónico en kg y presentación exacta en `TN`/`KG`) y auditoría completa. |
| `POST` | `/api/lots/{id}/cancel` | `PRODUCCION` (en `REGISTERED`/`PENDING_QA`), `ADMINISTRADOR`, `SUPERADMIN` (hasta `READY_FOR_CERTIFICATION`) | Anulación lógica auditada (`CANCELLED`) con motivo obligatorio (`>= 15` caracteres), rastro en `lot_histories` y `audit_logs`, sin borrado físico. Bloquea `REJECTED`, `IN_CERTIFICATION`, `CERTIFIED`, `READY_FOR_DISPATCH`, `DISPATCHED` y `CANCELLED` para todos los roles (`409 CONFLICT`). |
| `PATCH` | `/api/lots/{id}/status` | `LOTS_UPDATE` / Roles operativos | Ejecuta transiciones válidas de estado del lote y registra auditoría en `lot_histories`. |
| `GET` | `/api/lots/{id}/history` | `LOTS_VIEW` / `ADMINISTRADOR` / `SUPERADMIN` | Obtiene la línea de tiempo inmutable (`lot_histories`) del lote. |
| `GET` | `/api/products` | Autenticado | Lista el catálogo de especies hidrobiológicas y sus umbrales térmicos. |
| `POST` | `/api/products` | Autenticado | Registra un producto en el catálogo. |
| `GET` | `/api/public/traceability/verify/{token}` | **Pública** (`permitAll`) | Verificación pública QR sanitizada (`PublicTraceabilityDTO`: especie, planta, fechas, dictamen QA, temperatura, certificado SANIPES y despacho, sin exponer datos internos). |
| `GET` | `/api/public/traceability/{token}` | **Pública** (`permitAll`) | Alias público de compatibilidad para verificación QR por token. |

### 9.4. Calidad (QA), Evidencias Fotográficas, Cadena de Frío, Documentos, Certificación y Despacho

| Método | Endpoint | Controlador | Descripción |
| :--- | :--- | :--- | :--- |
| `GET` | `/api/quality/lot/{lotId}` | `QualityController` | Obtiene la última inspección organoléptica del lote. |
| `GET` | `/api/quality/lot/{lotId}/history` *(y `/api/quality/lots/{lotId}/inspections`)* | `QualityController` | Historial 1:N de inspecciones y reinspecciones QA del lote. |
| `POST` | `/api/quality/lot/{lotId}` | `QualityController` | Registra la inspección inicial organoléptica y parasitológica (`CONFORME`, `OBSERVADO`, `RECHAZADO`). |
| `POST` | `/api/quality/lot/{lotId}/reinspect` *(y `/api/quality/lots/{lotId}/reinspections`)* | `QualityController` | Registra una reinspección secuencial numerada sobre un lote observado. |
| `POST` | `/api/quality/inspections/{inspectionId}/evidence` | `QualityController` | Sube evidencia fotográfica (`multipart/form-data`) calculando y almacenando su hash SHA-256. |
| `GET` | `/api/quality/inspections/{inspectionId}/evidence` | `QualityController` | Lista evidencias activas de una inspección QA. |
| `GET` | `/api/quality/lots/{lotId}/evidence` | `QualityController` | Lista todas las evidencias fotográficas asociadas a un lote. |
| `GET` | `/api/quality/evidence/{evidenceId}` | `QualityController` | Transmite el archivo binario de evidencia (con verificación opcional `?verify=true`). |
| `GET` | `/api/quality/evidence/{evidenceId}/verify` | `QualityController` | Verifica en disco que el archivo físico coincida con el hash SHA-256 registrado en BD (`INTEGRITY_VERIFIED`). |
| `DELETE` | `/api/quality/inspections/{inspectionId}/evidence/{evidenceId}` | `QualityController` | Desactivación lógica auditada de una evidencia fotográfica. |
| `GET` | `/api/cold-chain/lot/{lotId}` | `ColdChainController` | Serie histórica de lecturas térmicas del lote (acepta ID numérico o código de lote). |
| `GET` | `/api/cold-chain/lot/{lotId}/profile` | `ColdChainController` | Perfil térmico consolidado del lote (mínima, máxima, promedio, frescura y alertas). |
| `GET` | `/api/cold-chain/lot/{lotId}/incidents` | `ColdChainController` | Lista incidentes térmicos generados por excursiones de temperatura. |
| `POST` | `/api/cold-chain/lot/{lotId}` | `ColdChainController` | Registra nueva medición de temperatura (°C) y dispara incidente automático si excede el umbral del producto. |
| `POST` | `/api/cold-chain/incidents/{incidentId}/review` | `ColdChainController` | Marca un incidente térmico como `UNDER_REVIEW`. |
| `POST` | `/api/cold-chain/incidents/{incidentId}/resolve` | `ColdChainController` | Resuelve un incidente térmico con justificación técnica y acciones correctivas. |
| `POST` | `/api/cold-chain/lot/{lotId}/resolve-alert` | `ColdChainController` | Resuelve la alerta térmica activa más reciente del lote. |
| `GET` | `/api/documents/lot/{lotId}` | `DocumentController` | Lista todas las versiones de documentos del expediente digital del lote. |
| `GET` | `/api/documents/lot/{lotId}/active` | `DocumentController` | Lista únicamente la última versión activa por tipo de documento. |
| `POST` | `/api/documents/lot/{lotId}/upload` | `DocumentController` | Sube un documento PDF real versionado automáticamente (`v1`, `v2`, ...) con hash SHA-256. |
| `POST` | `/api/documents/lot/{lotId}` | `DocumentController` | Registra metadatos de documento del lote. |
| `GET` | `/api/documents/{id}/download` | `DocumentController` | Descarga binaria autenticada de un documento PDF real por ID (validación de archivo físico, integridad SHA-256 y `Content-Disposition`). |
| `GET` | `/api/documents/{id}/verify` | `DocumentController` | Verificación bajo demanda (1 documento) de disponibilidad física e integridad SHA-256 (`AVAILABLE`/`UNAVAILABLE`/`STORAGE_UNAVAILABLE` y `VERIFIED`/`COMPROMISED`/`UNCHECKED`). |
| `GET` | `/api/documents/download/{fileName:.+}` | `DocumentController` | Descarga un documento PDF por nombre de archivo verificando su integridad SHA-256. |
| `GET` | `/api/certifications` | `CertificationController` | Lista todos los expedientes de certificación sanitaria SANIPES. |
| `GET` | `/api/certifications/lot/{lotId}` | `CertificationController` | Obtiene la certificación sanitaria asociada a un lote. |
| `POST` | `/api/certifications/lot/{lotId}/request` | `CertificationController` | Inicia el trámite de certificación sanitaria SANIPES validando prerrequisitos QA y cadena de frío. |
| `POST` | `/api/certifications/lot/{lotId}/approve` | `CertificationController` | Aprueba y emite el Certificado Sanitario Oficial (ej. `CS-2026-094182`). |
| `POST` | `/api/certifications/lot/{lotId}/enable-dispatch` | `CertificationController` | Habilita el lote certificado al estado `READY_FOR_DISPATCH`. |
| `GET` | `/api/dispatches/lot/{lotId}` | `DispatchController` | Obtiene los datos de despacho internacional (DUA, contenedor, precinto, puerto destino). |
| `POST` | `/api/dispatches/lot/{lotId}` | `DispatchController` | Autoriza y registra el despacho de exportación validando frescura térmica (`<= 12h`) y ausencia de alertas abiertas. |

### 9.5. Incidencias, Solicitudes de Servicio y Notificaciones (`IncidentController`, `ServiceRequestController`, `NotificationController`)

| Método | Endpoint | Autorización | Descripción |
| :--- | :--- | :--- | :--- |
| `POST` | `/api/incidents` | Cualquier rol autenticado (`6` roles) | Crea una incidencia manual o contextual (`application/json` o `multipart/form-data` con adjunto), calcula prioridad `P1`–`P4` y sincroniza con Jira Service Management. |
| `POST` | `/api/incidents/{id}/attachment` | Propietario / Admin / SuperAdmin | Adjunta evidencia a una incidencia existente y la reenvía a Jira. |
| `GET` | `/api/incidents/{id}/attachment` | Propietario / Admin / SuperAdmin | Descarga el archivo adjunto de una incidencia. |
| `GET` | `/api/incidents/my` | Cualquier rol autenticado | Lista las incidencias reportadas por el usuario autenticado. |
| `GET` | `/api/incidents/{id}` | Propietario / Admin / SuperAdmin | Obtiene el detalle de una incidencia (y refresca estado desde Jira cuando está habilitado). |
| `GET` | `/api/admin/incidents` | `ADMINISTRADOR`, `SUPERADMIN` | Lista consolidada de todas las incidencias del sistema para supervisión administrativa. |
| `POST` | `/api/admin/incidents/{id}/retry-sync` | `ADMINISTRADOR`, `SUPERADMIN` | Reintenta manualmente la sincronización con Jira de una incidencia en estado `PENDING` o `FAILED`. |
| `POST` | `/api/service-requests` | Cualquier rol autenticado | Crea una solicitud del catálogo de 6 servicios (`application/json` o `multipart/form-data`) y la sincroniza con Jira. |
| `POST` | `/api/service-requests/{id}/attachment` | Propietario / Admin / SuperAdmin | Sube archivo adjunto en los servicios que lo admiten (`SR-INF-03`, `SR-INF-04`, `SR-ACC-01`, `SR-ACC-02`). |
| `GET` | `/api/service-requests/{id}/attachment` | Propietario / Admin / SuperAdmin | Descarga el archivo adjunto de una solicitud de servicio. |
| `POST` | `/api/service-requests/{id}/refresh-from-jira` | Propietario / Admin / SuperAdmin | Sincroniza bajo demanda estado, resolución, aprobaciones y comentarios públicos desde Jira Cloud. |
| `GET` | `/api/service-requests/my` | Cualquier rol autenticado | Lista las solicitudes de servicio creadas por el usuario autenticado. |
| `GET` | `/api/service-requests/{id}` | Propietario / Admin / SuperAdmin | Obtiene el detalle de una solicitud de servicio y sus comentarios públicos sincronizados. |
| `GET` | `/api/admin/service-requests` | `ADMINISTRADOR`, `SUPERADMIN` | Lista consolidada de todas las solicitudes de servicio para administración. |
| `POST` | `/api/admin/service-requests/{id}/retry-sync` | `ADMINISTRADOR`, `SUPERADMIN` | Reintenta la sincronización con Jira de una solicitud en estado `PENDING` o `FAILED`. |
| `GET` | `/api/notifications` | Autenticado | Lista las notificaciones dirigidas al usuario o a su rol. |
| `GET` | `/api/notifications/unread-count` | Autenticado | Retorna el contador de notificaciones no leídas (`{"unreadCount": N}`). |
| `PATCH` | `/api/notifications/{id}/read` | Autenticado | Marca una notificación específica como leída. |
| `PATCH` | `/api/notifications/read-all` | Autenticado | Marca todas las notificaciones del usuario/rol como leídas. |

### 9.6. Administración Empresarial y Consola de SuperAdministración (`AdminController`, `SuperAdminController`, `SuperAdminSecurityController`, `UserController`, `RoleController`)

| Método | Endpoint | Autorización | Descripción |
| :--- | :--- | :--- | :--- |
| `GET` | `/api/admin/dashboard` | `ADMIN_DASHBOARD_VIEW` / `ADMINISTRADOR` | KPIs administrativos, conteo de usuarios activos/inactivos, roles, módulos y eventos recientes de auditoría. |
| `GET` | `/api/admin/users` *(y `/api/users`)* | `USERS_VIEW` / `ADMINISTRADOR` | Lista usuarios con filtros por búsqueda, rol y estado. |
| `GET` | `/api/admin/users/{id}` | `USERS_VIEW` / `ADMINISTRADOR` | Obtiene el detalle de un usuario por ID. |
| `POST` | `/api/admin/users` *(y `/api/users`)* | `USERS_CREATE` / `ADMINISTRADOR` | Crea un usuario validando alcance jerárquico (`ADMINISTRADOR` no puede crear usuarios `SUPERADMIN`). |
| `PUT` | `/api/admin/users/{id}` | `USERS_UPDATE` / `ADMINISTRADOR` | Actualiza datos y rol de un usuario dentro del alcance permitido. |
| `PATCH` | `/api/admin/users/{id}/status` | `USERS_DISABLE` / `ADMINISTRADOR` | Activa/desactiva un usuario y revoca inmediatamente sus sesiones activas si es deshabilitado. |
| `POST` | `/api/admin/users/{id}/reset-password` | `USERS_RESET_PASSWORD` / `ADMINISTRADOR` | Restablece la contraseña de un usuario dentro de su ámbito jerárquico y revoca sus sesiones activas. |
| `GET` | `/api/admin/users/{id}/history` | `AUDIT_VIEW` / `ADMINISTRADOR` | Historial paginado de auditoría de un usuario específico. |
| `GET` | `/api/admin/roles` *(y `/api/roles`)* | `ROLES_VIEW` / `ADMINISTRADOR` | Lista los 6 roles y sus permisos asignados. |
| `GET` | `/api/admin/roles/{id}` | `ROLES_VIEW` / `ADMINISTRADOR` | Obtiene un rol por ID con sus permisos. |
| `PUT` | `/api/admin/roles/{id}/permissions` | `ROLES_MANAGE` / `ADMINISTRADOR` | Actualiza los permisos de un rol (bloqueando modificaciones a `SUPERADMIN` o escalamiento fuera del propio alcance) y revoca las sesiones de los usuarios afectados. |
| `PATCH` | `/api/admin/roles/{id}/status` | `ROLES_MANAGE` / `ADMINISTRADOR` | Cambia el estado activo de un rol no privilegiado. |
| `GET` | `/api/admin/permissions` | `ROLES_VIEW` / `ADMINISTRADOR` | Lista el catálogo oficial de 23 permisos granulares. |
| `GET` | `/api/admin/modules` | `ADMIN_DASHBOARD_VIEW` / `ADMINISTRADOR` | Lista los 10 módulos funcionales del sistema. |
| `GET` | `/api/admin/audit` | `AUDIT_VIEW` / `ADMINISTRADOR` | Consulta paginada y filtrable de la bitácora inmutable `audit_logs`. |
| `GET` | `/api/superadmin/dashboard` | `ROLE_SUPERADMIN` | Dashboard global de gobierno y telemetría de plataforma. |
| `GET` | `/api/superadmin/security` | `ROLE_SUPERADMIN` | Resumen de seguridad, intentos denegados y estado de sesiones. |
| `GET/POST/PUT/PATCH` | `/api/superadmin/users/**`, `/api/superadmin/roles/**`, `/api/superadmin/permissions`, `/api/superadmin/modules`, `/api/superadmin/audit` | `ROLE_SUPERADMIN` | Gestión global sin restricción de ámbito jerárquico exclusiva para `SUPERADMIN`. |
| `GET/PUT` | `/api/superadmin/users/{id}/modules` | `ROLE_SUPERADMIN` | Gestión de excepciones individuales de acceso a módulos (`user_module_access`). |
| `GET/PUT` | `/api/superadmin/settings` | `ROLE_SUPERADMIN` | Consulta y actualización auditada de parámetros globales de seguridad y retención. |
| `GET` | `/api/superadmin/security/sessions` | `ROLE_SUPERADMIN` | Monitoreo en tiempo real de todas las sesiones registradas en `user_sessions`. |
| `POST` | `/api/superadmin/security/sessions/{sessionId}/revoke` | `ROLE_SUPERADMIN` | Revocación manual inmediata de una sesión activa con motivo auditado. |
| `GET` | `/api/superadmin/security/session-policies` | `ROLE_SUPERADMIN` | Lista las políticas de sesión configuradas para los 6 roles (`session_policies`). |
| `GET/PUT` | `/api/superadmin/security/session-policies/{role}` | `ROLE_SUPERADMIN` | Consulta o actualiza en caliente los tiempos de inactividad, expiración absoluta y preaviso de un rol. |

---

## 10. Seguridad JWT, RBAC y Protección contra Escalamiento de Privilegios (`BR-01`)

### 10.1. Autenticación JWT Vinculada a Sesión Activa (`sid`)
1. Al iniciar sesión (`POST /api/auth/login`), el backend valida las credenciales con `BCryptPasswordEncoder`, crea un registro `ACTIVE` en la tabla `user_sessions` y firma un JWT con algoritmo `HMAC-SHA256` que incluye el claim `sid` (`sessionId`) y el rol del usuario.
2. En cada petición autenticada, [`JwtAuthFilter.java`](./src/main/java/com/exportrace/config/JwtAuthFilter.java):
   - Verifica la firma y vigencia temporal del JWT. Si el token expiró, responde `HTTP 401` con `errorCode: "JWT_EXPIRED"`.
   - Consulta en base de datos el estado real del usuario (`activo = true`) y de su sesión (`user_sessions.status`). Si la sesión fue revocada (`status = 'REVOKED'`), responde inmediatamente `HTTP 401` con `errorCode: "SESSION_REVOKED"`, impidiendo cualquier operación incluso si el JWT aún no había alcanzado su fecha de expiración.
   - Carga dinámicamente desde la base de datos las autoridades reales del rol (`ROLE_<ROL>`), sus permisos efectivos en `role_permissions`, las excepciones individuales `MODULE_<CODIGO>` de `user_module_access` y, exclusivamente para `SUPERADMIN`, la autoridad en tiempo de ejecución `SUPERADMIN_ACCESS`.

### 10.2. Controles Estrictos contra Escalamiento de Privilegios (`BR-01`)
Implementados en [`RoleService.java`](./src/main/java/com/exportrace/service/RoleService.java), [`UserService.java`](./src/main/java/com/exportrace/service/UserService.java) y [`AdminController.java`](./src/main/java/com/exportrace/controller/AdminController.java):
- Un usuario con rol `ADMINISTRADOR` **no puede**:
  - Modificar los permisos ni desactivar el rol `SUPERADMIN`.
  - Asignar a ningún rol (incluido el suyo) permisos que el propio actor `ADMINISTRADOR` no posea actualmente en su conjunto de autoridades activas.
  - Asignar la autoridad reservada `SUPERADMIN_ACCESS`.
  - Crear usuarios con rol `SUPERADMIN`, promover cuentas existentes a `SUPERADMIN`, ni editar, desactivar o restablecer contraseñas de usuarios `SUPERADMIN` (ni de otros pares `ADMINISTRADOR` fuera de su alcance).
- Todo intento de violación (incluso invocando directamente la API REST sin pasar por el frontend) es bloqueado con **`HTTP 403 Forbidden`** y código estructurado **`errorCode: "PRIVILEGE_ESCALATION_BLOCKED"`**, dejando rastro en `audit_logs`.

---

## 11. Matriz Real de los 6 Roles y 23 Permisos del Catálogo (`65` Asignaciones Iniciales)

El catálogo oficial en la tabla `permissions` contiene exactamente **23 permisos granulares** distribuidos en los **10 módulos** del sistema. Tras la aplicación del script correctivo [`07_fix_inc_bug_01_admin_rbac_smarterasp.sql`](./database/mysql/smarterasp/07_fix_inc_bug_01_admin_rbac_smarterasp.sql) (`INC-BUG-01`), la tabla `role_permissions` registra exactamente **65 asignaciones** (`23 + 16 + 4 + 6 + 8 + 8 = 65`):

> **Nota sobre `SUPERADMIN_ACCESS`**: `SUPERADMIN_ACCESS` no es una fila de la tabla `permissions` (el catálogo en BD tiene 23 permisos); es una autoridad especial de runtime inyectada por `JwtAuthFilter` exclusivamente cuando el usuario autenticado posee el rol `SUPERADMIN`.

| # | Código de Permiso (`permissions.codigo`) | Módulo Asociado | `SUPERADMIN` | `ADMINISTRADOR` | `PRODUCCION` | `QA` | `LOGISTICA` | `GERENCIA` |
| :-: | :--- | :--- | :-: | :-: | :-: | :-: | :-: | :-: |
| 1 | `USERS_VIEW` | `ADMINISTRACION` | ✅ | ✅ | — | — | — | — |
| 2 | `USERS_CREATE` | `ADMINISTRACION` | ✅ | ✅ | — | — | — | — |
| 3 | `USERS_UPDATE` | `ADMINISTRACION` | ✅ | ✅ | — | — | — | — |
| 4 | `USERS_DISABLE` | `ADMINISTRACION` | ✅ | ✅ | — | — | — | — |
| 5 | `USERS_RESET_PASSWORD` | `ADMINISTRACION` | ✅ | ✅ *(Script 07)* | — | — | — | — |
| 6 | `ROLES_VIEW` | `ADMINISTRACION` | ✅ | ✅ | — | — | — | — |
| 7 | `ROLES_MANAGE` | `ADMINISTRACION` | ✅ | ✅ *(Script 07)* | — | — | — | — |
| 8 | `ADMIN_DASHBOARD_VIEW` | `ADMINISTRACION` | ✅ | ✅ | — | — | — | — |
| 9 | `LOTS_VIEW` | `LOTES` | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
| 10 | `LOTS_CREATE` | `LOTES` | ✅ | — | ✅ | — | — | — |
| 11 | `LOTS_UPDATE` | `LOTES` | ✅ | — | ✅ | — | — | — |
| 12 | `QUALITY_VIEW` | `CALIDAD` | ✅ | ✅ | ✅ | ✅ | — | ✅ |
| 13 | `QUALITY_MANAGE` | `CALIDAD` | ✅ | — | — | ✅ | — | — |
| 14 | `COLD_CHAIN_VIEW` | `FRIO` | ✅ | ✅ | — | ✅ | ✅ | ✅ |
| 15 | `COLD_CHAIN_MANAGE` | `FRIO` | ✅ | — | — | ✅ | — | — |
| 16 | `LOGISTICS_VIEW` | `LOGISTICA` | ✅ | ✅ | — | — | ✅ | ✅ |
| 17 | `LOGISTICS_MANAGE` | `LOGISTICA` | ✅ | — | — | — | ✅ | — |
| 18 | `CERTIFICATION_VIEW` | `CERTIFICACION` | ✅ | ✅ | — | ✅ | ✅ | ✅ |
| 19 | `CERTIFICATION_MANAGE` | `CERTIFICACION` | ✅ | — | — | — | ✅ | — |
| 20 | `DISPATCH_VIEW` | `DESPACHO` | ✅ | ✅ | — | — | ✅ | ✅ |
| 21 | `DISPATCH_MANAGE` | `DESPACHO` | ✅ | — | — | — | ✅ | — |
| 22 | `EXECUTIVE_DASHBOARD_VIEW` | `GERENCIA` | ✅ | ✅ | — | — | — | ✅ |
| 23 | `AUDIT_VIEW` | `AUDITORIA` | ✅ | ✅ | — | — | — | ✅ |
| **Total** | **23 permisos en catálogo** | **10 módulos** | **23** | **16** | **4** | **6** | **8** | **8** |

---

## 12. Gestión de Sesiones, Revocación e Inactividad

Las políticas de sesión se almacenan por rol en la tabla `session_policies` y pueden ajustarse en tiempo real desde la consola de `SUPERADMIN`:

| Rol | Inactividad Máxima (`idle_timeout_minutes`) | Duración Absoluta (`absolute_timeout_minutes`) | Preaviso de Expiración (`warning_before_minutes`) |
| :--- | :-: | :-: | :-: |
| **`SUPERADMIN`** | `15 min` | `120 min` (2 h) | `2 min` |
| **`ADMINISTRADOR`** | `20 min` | `240 min` (4 h) | `2 min` |
| **`QA`** | `30 min` | `360 min` (6 h) | `2 min` |
| **`PRODUCCION`** | `60 min` | `480 min` (8 h) | `5 min` |
| **`LOGISTICA`** | `45 min` | `480 min` (8 h) | `5 min` |
| **`GERENCIA`** | `30 min` | `240 min` (4 h) | `2 min` |

### Causales de Revocación Automática e Inmediata (`status = 'REVOKED'`)
1. **Modificación de permisos de un rol (`PUT /api/admin/roles/{id}/permissions`)**: Revoca automáticamente todas las sesiones activas de los usuarios que pertenecen a dicho rol para obligar a que obtengan un nuevo contexto de seguridad.
2. **Cambio de rol, desactivación de usuario o restablecimiento de contraseña**: Revoca de inmediato todas las sesiones activas del usuario afectado.
3. **Revocación manual por `SUPERADMIN` (`POST /api/superadmin/security/sessions/{id}/revoke`)**.
4. **Política de seguridad de cutover (`08_reconcile_render_post_ext11_smarterasp.sql`)**: Las `6` sesiones históricas migradas quedaron en estado `REVOKED` (`0` sesiones activas heredadas).
5. **Prohibición de reactivación vía Refresh Token**: Una sesión en estado `REVOKED` jamás puede reactivarse mediante `POST /api/auth/refresh`; el endpoint devuelve `HTTP 401` con `errorCode: "SESSION_REVOKED"`.

---

## 13. Módulos Funcionales y Trazabilidad de Lotes

El flujo operativo de trazabilidad de un lote (`Lot`) sigue una máquina de estados controlada y auditada en `lot_histories`:

```mermaid
stateDiagram-v2
    [*] --> REGISTERED: Registro en planta (PRODUCCION)
    REGISTERED --> UNDER_QA_INSPECTION: Envío a evaluación QA
    UNDER_QA_INSPECTION --> READY_FOR_CERTIFICATION: Inspección QA CONFORME + Evidencia SHA-256
    UNDER_QA_INSPECTION --> QA_OBSERVED: Inspección QA OBSERVADO
    UNDER_QA_INSPECTION --> QA_REJECTED: Inspección QA RECHAZADO (Bloqueo final)
    QA_OBSERVED --> READY_FOR_CERTIFICATION: Reinspección QA CONFORME
    QA_OBSERVED --> QA_REJECTED: Reinspección QA RECHAZADO
    READY_FOR_CERTIFICATION --> CERTIFICATION_IN_PROGRESS: Solicitud SANIPES (LOGISTICA)
    CERTIFICATION_IN_PROGRESS --> CERTIFIED: Emisión Certificado Sanitario SANIPES
    CERTIFIED --> READY_FOR_DISPATCH: Habilitación de embarque
    READY_FOR_DISPATCH --> DISPATCHED: Despacho autorizado (Frío <= 12h y 0 alertas abiertas)
    REGISTERED --> CANCELLED: Anulación lógica auditada (>=15 chars)
    UNDER_QA_INSPECTION --> CANCELLED: Anulación (ADMIN/SUPERADMIN)
    QA_OBSERVED --> CANCELLED: Anulación (ADMIN/SUPERADMIN)
    READY_FOR_CERTIFICATION --> CANCELLED: Anulación sin trámite SANIPES (ADMIN/SUPERADMIN)
```

> **Regla de Inmutabilidad Terminal (`v1.0.0-rc.3`)**: `REJECTED` (descarte técnico definitivo), `IN_CERTIFICATION`, `CERTIFIED`, `READY_FOR_DISPATCH`, `DISPATCHED` y `CANCELLED` bloquean la transición hacia `CANCELLED` para **todos los roles** (incluyendo `ADMINISTRADOR` y `SUPERADMIN`, respondiendo `409 CONFLICT`).

- **Precisión Canónica de Pesos (`v1.0.0-rc.3`)**: El almacenamiento canónico permanece en `peso_neto_kg` (`Double` en kilogramos). `ProductionInfoDTO` expone `netWeightKg` y deriva `quantity` mediante `BigDecimal` exacto (`pesoNetoKg / 1000` para `TN`, `pesoNetoKg` para `KG`), evitando redondeos indebidos de toneladas (p. ej. `28.5 TN` y `28.125 TN` se conservan íntegros en listado, detalle y edición).

- **Evidencias Fotográficas QA (`qa_evidences`) y Documentos (`documents`)**: Cada archivo subido se valida por tipo MIME y firma mágica, se almacena con nombre UUID y se registra su hash criptográfico **SHA-256** para verificación posterior de no alteración.
- **Control de Cadena de Frío (`cold_chain_records` y `cold_chain_incidents`)**: Evalúa automáticamente cada lectura contra los umbrales térmicos de la especie (`temp_optima_min`, `temp_optima_max`, `temp_critica_max`). Si existe una excursión térmica no resuelta o la última lectura supera las `12` horas (`COLD_CHAIN_MAX_READING_AGE_HOURS`), el backend bloquea la autorización de despacho.

---

## 14. Gestión de Incidencias y Solicitudes de Servicio mediante Jira Service Management

### 14.1. Arquitectura *Store-and-Forward* y Permisos Transversales (`INC-BUG-01`)
- **Permiso transversal de reporte**: Cualquier usuario autenticado de los **6 roles** (`SUPERADMIN`, `ADMINISTRADOR`, `QA`, `PRODUCCION`, `LOGISTICA`, `GERENCIA`) puede registrar incidencias (`POST /api/incidents`) y solicitudes de servicio (`POST /api/service-requests`). El backend toma la identidad (`reporterUserId`, `reporterUsername`, `reporterEmail`, `reporterRole`) directamente del usuario autenticado en sesión JWT.
- **Persistencia local primero (*Store-and-Forward*)**: El ticket se guarda primero en una transacción corta en MySQL con un `correlation_id` UUID v4 único y estado de sincronización `PENDING`. Inmediatamente después, fuera de la transacción de base de datos, `JiraIncidentService` sincroniza el ticket (y su archivo adjunto si existe) hacia Jira Service Management Cloud (`proyecto EXT`), actualizando `jira_issue_key` (ej. `EXT-14`), `jira_request_id` y `sync_status = 'SYNCED'`. Si Jira no está disponible o está deshabilitado (`JIRA_ENABLED=false`), el registro local se conserva íntegro para reintento posterior (`retry-sync`).

### 14.2. Catálogo de 6 Solicitudes de Servicio (`ServiceRequestService`)

| Código | Título del Servicio | Categoría | SLA Objetivo | Requiere Aprobación | Admite Adjunto |
| :--- | :--- | :--- | :--- | :-: | :-: |
| **`SR-INF-01`** | Consultar el seguimiento completo de un lote | Solicitudes de información | `4 horas hábiles` | No | No |
| **`SR-INF-02`** | Consultar los documentos y el expediente de un lote | Solicitudes de información | `4 horas hábiles` | No | No |
| **`SR-INF-03`** | Reportar problema en la información de un lote | Solicitudes de información | `4 horas hábiles para resultado inicial` | No | Sí |
| **`SR-INF-04`** | Solicitar corrección de información de un lote | Solicitudes de información | `1 día hábil desde aprobación` | **Sí** (`PENDING_APPROVAL`) | Sí |
| **`SR-ACC-01`** | Solicitar la creación o activación de una cuenta | Solicitudes de acceso | `1 día hábil desde aprobación` | **Sí** (`PENDING_APPROVAL`) | Sí |
| **`SR-ACC-02`** | Solicitar cambio o retiro de permisos de acceso | Solicitudes de acceso | `1 día hábil desde aprobación` | **Sí** (`PENDING_APPROVAL`) | Sí |

---

## 15. Matriz ITIL de Impacto, Urgencia, Prioridades P1–P4 y Objetivos SLA

En [`IncidentPriorityService.java`](./src/main/java/com/exportrace/service/IncidentPriorityService.java) e [`IncidentPriority.java`](./src/main/java/com/exportrace/entity/enums/IncidentPriority.java), el usuario selecciona el **Impacto** (`HIGH`, `MEDIUM`, `LOW`) y responde la pregunta guiada de **Continuidad del Trabajo** (`WorkContinuity`), que se traduce determinísticamente en **Urgencia**:
- `NO_PUEDE_CONTINUAR` → Urgencia **`HIGH`**
- `CONTINUA_PARCIALMENTE` → Urgencia **`MEDIUM`**
- `PUEDE_CONTINUAR` → Urgencia **`LOW`**

### 15.1. Matriz de Prioridad (`Impacto × Urgencia`)

| Impacto \ Urgencia (Continuidad) | `HIGH` (`NO_PUEDE_CONTINUAR`) | `MEDIUM` (`CONTINUA_PARCIALMENTE`) | `LOW` (`PUEDE_CONTINUAR`) |
| :--- | :-: | :-: | :-: |
| **`HIGH` (Alto)** | **`P1_CRITICAL`** (`Highest`) | **`P2_HIGH`** (`High`) | **`P3_MEDIUM`** (`Medium`) |
| **`MEDIUM` (Medio)** | **`P2_HIGH`** (`High`) | **`P3_MEDIUM`** (`Medium`) | **`P4_LOW`** (`Low`) |
| **`LOW` (Bajo)** | **`P3_MEDIUM`** (`Medium`) | **`P4_LOW`** (`Low`) | **`P4_LOW`** (`Low`) |

### 15.2. Objetivos SLA y Correspondencia con Jira Service Management (Calendario `ExporTrace 8x5 - Lima`)

| Prioridad ExporTrace | Etiqueta | Prioridad en Jira Cloud | Cola en Jira Service Management | SLA Primera Respuesta | SLA Resolución |
| :--- | :--- | :--- | :--- | :-: | :-: |
| **`P1_CRITICAL`** | `P1 - Crítica` | `Highest` | Cola `P1` | **15 minutos** | **2 horas** (`120 min`) |
| **`P2_HIGH`** | `P2 - Alta` | `High` | Cola `P2` | **30 minutos** | **4 horas** (`240 min`) |
| **`P3_MEDIUM`** | `P3 - Media` | `Medium` | Cola `P3` | **2 horas** (`120 min`) | **8 horas** (`480 min`) |
| **`P4_LOW`** | `P4 - Baja` | `Low` | Cola `P4` | **4 horas** (`240 min`) | **24 horas** (`1440 min`) |

*(Las incidencias sin información suficiente en Jira reciben la etiqueta `requiere-triaje` y se ubican en la quinta cola de pendientes de clasificación).*

---

## 16. Monitoreo mediante Prometheus, Grafana y Alertmanager

- **Exposición Mínima y Segura de Actuator**: En [`application.properties`](./src/main/resources/application.properties), únicamente se exponen `/actuator/health` y `/actuator/prometheus`. Todos los demás endpoints internos (`env`, `beans`, `configprops`, `heapdump`, `threaddump`, `mappings`, `loggers`, `shutdown`) están explícitamente excluidos.
- **Protección con Token Independiente (`MonitoringTokenAuthFilter`)**:
  - `GET /actuator/health` es público (`show-details=never`) para el health check de Render.
  - `GET /actuator/prometheus` exige la cabecera `Authorization: Bearer <MONITORING_TOKEN>`, validada mediante comparación en tiempo constante (`MessageDigest.isEqual`) y otorgando exclusivamente la autoridad `SCOPE_PROMETHEUS_READ` (un JWT de usuario normal no puede leer `/actuator/prometheus`, y `MONITORING_TOKEN` no permite acceder a `/api/**`).
- **Etiqueta de Aplicación**: Todas las métricas Micrometer incluyen `application="exportrace-backend"` para su recolección por **Prometheus**, visualización en tableros de **Grafana** y evaluación de reglas de alerta en **Alertmanager**.

---

## 17. Migración MySQL 8.0.46, Procedimientos de Respaldo y Restauración

### 17.1. Estado Confirmado de la Base de Datos Remota en SmarterASP.NET (`v1.0.0-rc.2`)
La migración remota sobre `db_ad18ce_exportracebd` (`mysql5049.site4now.net:3306`, motor **MySQL 8.0.46**) fue ejecutada y validada con éxito:
- **Conexión y Cifrado**: `TLSv1.3` (`TLS_AES_256_GCM_SHA384`).
- **Scripts Aplicados**:
  - [`01_schema_smarterasp.sql`](./database/mysql/smarterasp/01_schema_smarterasp.sql) + importación base (`225` registros).
  - [`07_fix_inc_bug_01_admin_rbac_smarterasp.sql`](./database/mysql/smarterasp/07_fix_inc_bug_01_admin_rbac_smarterasp.sql) (v2): precondiciones `PASS`, postcondiciones `PASS_READY_TO_COMMIT`, código de salida `0` (`ADMINISTRADOR` actualizado a `16` permisos; `65` asignaciones RBAC totales).
  - `08_reconcile_render_post_ext11_smarterasp.sql` (v2, excluido de Git por `BR-05`): precondiciones `PASS`, `0` conflictos, postcondiciones `PASS_READY_TO_COMMIT`, código de salida `0`.
  - [`03_validation_smarterasp_v2.sql`](./database/mysql/smarterasp/03_validation_smarterasp_v2.sql): **`PASS`** en todos los bloques (`23` tablas `InnoDB` `utf8mb4_unicode_ci`, `23` PK, `23` FK con `0` huérfanos, `18` UNIQUE con `0` duplicados, **`237` registros totales**, `3` incidencias `EXT-1=IN_PROGRESS`, `EXT-14=RESOLVED`, `EXT-19=REPORTED`, `13` solicitudes de servicio, `2` comentarios públicos `10000` y `10001`, `66` registros de auditoría intactos y `6` sesiones `REVOKED` / `0` activas).

### 17.2. Scripts de Respaldo y Restauración y Documentación Técnica Enlazada
- **Guía de Importación y Acta SmarterASP.NET**: [`database/mysql/smarterasp/README_IMPORTACION_SMARTERASP.md`](./database/mysql/smarterasp/README_IMPORTACION_SMARTERASP.md)
- **Guía General de Migración SQLite → MySQL 8**: [`database/mysql/README_MIGRATION_SQLITE_MYSQL.md`](./database/mysql/README_MIGRATION_SQLITE_MYSQL.md)
- **Guía de Contingencia PostgreSQL**: [`database/postgresql/cpanel/README_MIGRATION_CPANEL.md`](./database/postgresql/cpanel/README_MIGRATION_CPANEL.md)
- **Script de Respaldo MySQL**: [`database/mysql/smarterasp/04_backup_mysql_smarterasp.ps1`](./database/mysql/smarterasp/04_backup_mysql_smarterasp.ps1) (genera volcado `.sql` transaccional `--single-transaction` y manifiesto SHA-256).
- **Script de Restauración MySQL**: [`database/mysql/smarterasp/05_restore_mysql_smarterasp.ps1`](./database/mysql/smarterasp/05_restore_mysql_smarterasp.ps1) (verifica integridad SHA-256 antes de restaurar).
- **Verificador Java de Conexión y TLS Remoto**: [`MysqlRemoteConnectionCheck.java`](./src/main/java/com/exportrace/migration/MysqlRemoteConnectionCheck.java) (`VERIFY_IDENTITY` por defecto).

---

## 18. Pruebas Automatizadas y Comandos para Ejecutarlas

El proyecto cuenta con **205 pruebas automatizadas** distribuidas en **21 suites de prueba** bajo `src/test/java/com/exportrace/`:

```bash
# Ejecutar toda la suite de pruebas automatizadas
mvn -B clean test

# Ejecutar suites focalizadas de cierre UAT RC.3, regla P0 OBS-RC3-02 y almacenamiento S3/R2
mvn -B test -Dtest=UatRc3ClosureServiceTest,MandatoryDocumentsP0RuleTest,S3CompatibleObjectStorageServiceTest

# Ejecutar pruebas y empaquetar el JAR ejecutable
mvn -B clean test package
```

### Cobertura de las Suites Principales
- `MandatoryDocumentsP0RuleTest`: 10 pruebas unitarias/integración de la regla documental obligatoria P0 (`OBS-RC3-02` Opción A): bloqueo `422` sin documentos, solo `DECLARACION_JURADA`, solo `TICKET_PESAJE`, dos documentos del mismo tipo, documento inactivo, archivo físico inexistente/registro ficticio y archivo corrupto (SHA-256 distinto); bloqueo controlado `503` sin marcar archivos perdidos ante indisponibilidad de almacenamiento; habilitación de `READY_FOR_CERTIFICATION` con ambos documentos válidos; y revalidación obligatoria al solicitar certificación (`IN_CERTIFICATION`).
  - *Nota operativa en QA*: al registrar una inspección con resultado `CONFORME`, `QualityService` invoca la transición a `READY_FOR_CERTIFICATION` dentro de la misma transacción; si falta `DECLARACION_JURADA` o `TICKET_PESAJE` válido, se rechaza con `HTTP 422` indicando exactamente el documento faltante/no verificable (las inspecciones `OBSERVADO` o `NO_CONFORME` continúan registrándose normalmente sin exigir el expediente completo).
- `UatRc3ClosureServiceTest`: Cierre UAT `v1.0.0-rc.3` (`BR-UAT-01`..`07`): alta limpia sin temperaturas/documentos sintéticos, edición y anulación controlada (`POST /api/lots/{id}/cancel`), bloqueo de `REJECTED -> CANCELLED` para `PRODUCCION`/`ADMINISTRADOR`/`SUPERADMIN`, precisión decimal de pesos (`28.5 TN`, `28.125 TN`, enteros y `KG`), descarga binaria segura de PDFs, saneamiento `500`/`503` con `correlationId` e idempotencia concurrente (`X-Idempotency-Key` con 4 hilos simultáneos).
- `S3CompatibleObjectStorageServiceTest`: Pruebas unitarias del adaptador S3/Cloudflare R2 (`STORAGE_PROVIDER=s3`), validación preventiva de endpoint con bucket embebido (`OBS-RC3-03`), prefijo de claves, `PutObject`/`GetObject`/SHA-256 y fail-closed ante configuración incompleta.
- `IncidentRbacRegressionIntegrationTest`: 18 escenarios `INC-RBAC-01` a `INC-RBAC-18` (creación de incidencias por los 6 roles), prevención de escalamiento de privilegios `BR-01` (`PRIVILEGE_ESCALATION_BLOCKED`), diferenciación `SESSION_REVOKED` vs `JWT_EXPIRED` y pruebas transaccionales `v2` de los scripts `07`, `08` y `03`.
- `MysqlMigrationAndConcurrencyIntegrationTest`: Migración SQLite → MySQL 8.0, validación de esquema con `ddl-auto=validate`, 12 hilos de escritura concurrente en InnoDB sin bloqueos y Optimistic Locking (`@Version`).
- `PostgresqlMigrationAndConcurrencyIntegrationTest`: Validación integral del perfil de contingencia PostgreSQL 16 (`PG-01` a `PG-25`).
- `SecurityRbacIntegrationTest`, `UserDeactivationSecurityTest`, `PrometheusMonitoringSecurityIntegrationTest`, `ServiceRequestCatalogAndSyncIntegrationTest`, `JiraIncidentSyncTest`, `LotStateMachineServiceTest`, `ColdChainServiceTest`, `ColdChainFreshnessTest`, `QualityReinspectionServiceTest`, `QaEvidenceServiceTest`, `DocumentVersioningServiceTest`.

---

## 19. GitHub Actions CI y Procedimiento de Despliegue en Render

### 19.1. Integración Continua en GitHub Actions ([`.github/workflows/ci.yml`](./.github/workflows/ci.yml))
El workflow **ExporTrace CI** se ejecuta automáticamente en cada `push` y `pull_request` hacia `main`:
1. Levanta contenedores de servicio reales **`mysql:8.0`** (puerto `3307`, base `exportrace_db`) y **`postgres:16-alpine`** (puerto `5433`, base `ecorescateprueba_exportrace_pg`) con health checks activos.
2. Configura **Java 21 (Eclipse Temurin)** con caché de dependencias Maven.
3. Ejecuta `mvn -B clean test` (validando la suite de pruebas contra MySQL 8, PostgreSQL 16 y SQLite).
4. Empaqueta el artefacto `target/exportrace-ica-backend-1.0.0.jar` (`mvn -B package -DskipTests`) y lo publica como artefacto del workflow.

### 19.2. Procedimiento Controlado de Despliegue en Render (`exportrace-backend`) y Rollback (`v1.0.0-rc.3`)

El servicio en Render utiliza el [`Dockerfile`](./Dockerfile) multi-etapa de la raíz del repositorio y despliega desde la rama `main`:

#### Despliegue Controlado (`v1.0.0-rc.3`)
1. **Respaldo previo obligatorio**: Confirmar el último respaldo horario exitoso de MySQL 8 (`ExporTrace_MySQL_Backup_Hourly`, copia 3-2-1 verificada por SHA-256). No requiere cambios DDL en MySQL 8 (`JPA_DDL_AUTO=validate` intacto sobre las 23 tablas).
2. **Variables de entorno en Render**: Verificar `SPRING_PROFILES_ACTIVE=mysql`, `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`, `JPA_DDL_AUTO=validate`, `EXPORTRACE_SEED_DEMO_DATA=false`, `JWT_SECRET`, `CORS_ALLOWED_ORIGINS`, `JIRA_*`, `MONITORING_TOKEN` y `STORAGE_PROVIDER`.
   - Mantener `STORAGE_PROVIDER=local` hasta concluir la validación de laboratorio de Cloudflare R2 y el saneamiento/inventario de referencias históricas.
   - Al activar Cloudflare R2 en un cambio separado: configurar `STORAGE_PROVIDER=s3` junto con `STORAGE_S3_ENDPOINT`, `STORAGE_S3_BUCKET`, `STORAGE_S3_REGION=auto`, `STORAGE_S3_ACCESS_KEY_ID`, `STORAGE_S3_SECRET_ACCESS_KEY`, `STORAGE_S3_KEY_PREFIX` y `STORAGE_S3_PATH_STYLE_ACCESS=true`.
3. **Publicación controlada**: Fusionar la rama de cierre `v1.0.0-rc.3` hacia `main` tras aprobación de CI y etiquetar `v1.0.0-rc.3`.
4. **Verificación post-despliegue**:
   - Confirmar en logs el arranque de `ExporTraceMysqlHikariPool` y la validación `ddl-auto=validate` de las 23 tablas.
   - Verificar `GET https://exportrace-backend.onrender.com/api/health` → `{"status":"UP","database":"MySQL (8.0.46)",...}` y `GET /actuator/health` → `{"status":"UP"}`.
   - Ejecutar prueba humo: login, creación/edición de lote con peso decimal (`28.5 TN`), validación de descarga PDF y reporte de incidencia.

#### Procedimiento de Rollback Seguro
1. **Rollback de aplicación en Render (< 5 min)**: En el panel de Render (`exportrace-backend` → *Events*), ejecutar **Rollback to previous deploy** hacia el commit/tag `v1.0.0-rc.2` (no requiere reversión de esquema porque `v1.0.0-rc.3` no altera DDL).
2. **Rollback de almacenamiento (si `STORAGE_PROVIDER=s3` fue activado)**: Cambiar `STORAGE_PROVIDER=local` en Render Environment Variables y reiniciar el servicio.
3. **Rollback de datos (solo ante corrupción crítica)**: Restaurar desde el último respaldo verificado SHA-256 usando `05_restore_mysql_smarterasp.ps1` sobre instancia aislada primero y luego en ventana de mantenimiento controlada.

---

## 20. Limitaciones Conocidas, Riesgos Pendientes y Estado Real de la Versión `v1.0.0-rc.3`

### 20.1. Tabla de Estado Real Diferenciado por Actividad (`v1.0.0-rc.3`)

| Actividad / Componente | Estado Real Actual | Detalle y Evidencia |
| :--- | :--- | :--- |
| **Despliegue base `v1.0.0-rc.2` en Render + MySQL 8.0.46 (SmarterASP.NET)** | **EN OPERACIÓN (`PASS`)** | `23` tablas `InnoDB` (`utf8mb4_unicode_ci`), integración Jira Service Management Cloud, monitoreo Prometheus/Grafana/Alertmanager y respaldos horarios automáticos 3-2-1 validados. |
| **Cierre funcional UAT `v1.0.0-rc.3` (`BR-UAT-01`..`07`, pesos, `REJECTED -> CANCELLED`, `OBS-RC3-01`..`03`)** | **COMPLETADO Y VERIFICADO EN RAMA LOCAL (`fix/uat-rc3-closure`)** | Suite Maven (`205` pruebas, `0` fallos, `0` errores), Vitest (`24/24`) + `build` + `lint` (`0` errores), MySQL 8 `JPA_DDL_AUTO=validate` (`UP`) y evidencias visuales UAT actualizadas. Listo para autorización de publicación `v1.0.0-rc.3`. |
| **Certificado TLS X.509 con SAN para `sslMode=VERIFY_IDENTITY`** | **EXCEPCIÓN TEMPORAL ACADÉMICA (PENDIENTE DEL PROVEEDOR)** | `mysql5049.site4now.net:3306` presenta certificado autogenerado por MySQL sin SAN; se opera sobre `TLSv1.3` (`TLS_AES_256_GCM_SHA384`) con `sslMode=REQUIRED` hasta atención del proveedor. |
| **Almacenamiento persistente Cloudflare R2 (`STORAGE_PROVIDER=s3`)** | **VALIDADO EN LABORATORIO (`12/12 PASS`) / LISTO PARA PRODUCCIÓN (`exportrace-prod-files`)** | Integración real validada (`R2-01`..`R2-12`) en bucket privado `exportrace-test-files` con `OBS-RC3-01` y `OBS-RC3-03` cerrados. Producción usará bucket dedicado `exportrace-prod-files` y token exclusivo tras inventario/conservación de archivos históricos. |
| **Independencia operativa de scripts de respaldo Semana 16** | **COMPLETADO Y VALIDADO (`LastTaskResult=0`, `HEALTHY`)** | Scripts copiados y sellados con SHA-256 en `C:\ExporTrace_Backups\mysql\scripts\v1.0-semana16\` (`MANIFEST_SHA256.txt`); wrapper actualizado y validado en ejecución controlada (`ExporTrace_MySQL_Backup_Hourly` `HEALTHY`, 3-2-1 verificado en `C:`, `D:` y `OneDrive` AES-256). |
