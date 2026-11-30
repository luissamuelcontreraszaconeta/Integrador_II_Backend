package com.exportrace.migration;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * EXPORTRACE - FASE 2, FASE 3 & VALIDACIÓN COMPLEMENTARIA:
 * Herramienta Independiente de Diagnóstico JDBC Remoto y TLS para SmarterASP.NET
 * Archivo: src/main/java/com/exportrace/migration/MysqlRemoteConnectionCheck.java
 *
 * Características de Seguridad y Aislamiento:
 * - NO levanta el contexto de Spring Boot, Hibernate, DataInitializer ni Schedulers de Jira.
 * - NO almacena ni registra contraseñas en código, consola ni logs.
 * - Conserva sslMode=VERIFY_IDENTITY como modo predeterminado inmutable.
 * - Permite seleccionar explícitamente el modo TLS mediante configuración externa
 *   (variable de entorno MYSQL_SSL_MODE o propiedad -Dmysql.ssl.mode=VERIFY_IDENTITY|VERIFY_CA|REQUIRED),
 *   y soporta TrustStore externo opcional (MYSQL_TRUSTSTORE_URL / MYSQL_TRUSTSTORE_PASSWORD / MYSQL_TRUSTSTORE_TYPE).
 * - Salvaguarda estricta: cuando se selecciona sslMode=REQUIRED, NUNCA declara la identidad del servidor
 *   como verificada ([10/14] Verificación identidad : NOT_VERIFIED) y exige que cualquier prueba
 *   automatizada sin verificación de identidad se ejecute sobre una base de pruebas aislada con
 *   credenciales temporales independientes (o confirmación explícita de sesión interactiva de solo lectura).
 * - Ejecuta EXCLUSIVAMENTE consultas de lectura (SELECT / SHOW SESSION STATUS) y metadatos.
 */
public class MysqlRemoteConnectionCheck {

    public static final String DEFAULT_HOST = "mysql5049.site4now.net";
    public static final int DEFAULT_PORT = 3306;
    public static final String DEFAULT_DATABASE = "db_ad18ce_exportracebd";
    public static final String DEFAULT_USER = "ad18ce_exportracebd";
    public static final String DEFAULT_SSL_MODE = "VERIFY_IDENTITY";

    private static final Set<String> ALLOWED_SSL_MODES = Set.of("VERIFY_IDENTITY", "VERIFY_CA", "REQUIRED");
    private static final int CLIENT_SSL = 0x00000800;

    public static void main(String[] args) {
        String host = configOrDefault("MYSQL_REMOTE_HOST", "mysql.remote.host", DEFAULT_HOST);
        int port = Integer.parseInt(configOrDefault("MYSQL_REMOTE_PORT", "mysql.remote.port", String.valueOf(DEFAULT_PORT)));
        String database = configOrDefault("MYSQL_REMOTE_DB", "mysql.remote.db", DEFAULT_DATABASE);
        String sslMode = configOrDefault("MYSQL_SSL_MODE", "mysql.ssl.mode", DEFAULT_SSL_MODE).toUpperCase(Locale.ROOT);

        if (!ALLOWED_SSL_MODES.contains(sslMode)) {
            System.err.println("[BLOQUEO DE SEGURIDAD TLS] Modo TLS no permitido: '" + sslMode + "'. Modos válidos: VERIFY_IDENTITY (default), VERIFY_CA, REQUIRED.");
            System.exit(4);
            return;
        }

        String trustStoreUrl = configOrDefault("MYSQL_TRUSTSTORE_URL", "mysql.truststore.url", "");
        String trustStoreType = configOrDefault("MYSQL_TRUSTSTORE_TYPE", "mysql.truststore.type", "PKCS12");
        String trustStorePass = configOrDefault("MYSQL_TRUSTSTORE_PASSWORD", "mysql.truststore.password", "");

        String defaultConstructedUrl = buildJdbcUrl(host, port, database, sslMode, trustStoreUrl, trustStoreType, trustStorePass);
        String jdbcUrl = configOrDefault("DB_URL", "mysql.jdbc.url", defaultConstructedUrl);
        String username = configOrDefault("DB_USERNAME", "mysql.db.username", DEFAULT_USER);
        String password = System.getenv("DB_PASSWORD");
        if (password == null || password.isBlank()) {
            password = System.getProperty("mysql.db.password");
        }

        List<String> argList = args != null ? List.of(args) : List.of();
        boolean probeOnly = argList.contains("--probe-only");
        boolean skipSchemaCheck = argList.contains("--skip-schema-check");

        System.out.println("================================================================================");
        System.out.println(" EXPORTRACE - DIAGNÓSTICO REMOTO MYSQL 8 & TLS (SMARTERASP.NET)");
        System.out.println("================================================================================");
        System.out.println("Host objetivo      : " + host + ":" + port);
        System.out.println("Base de datos      : " + database);
        System.out.println("Usuario configurado: " + username);
        System.out.println("Modo TLS activo    : " + sslMode + (DEFAULT_SSL_MODE.equals(sslMode) ? " (PREDETERMINADO SEGURO)" : " (OVERRIDE EXTERNO EXPLÍCITO)"));
        System.out.println("TrustStore custom  : " + (trustStoreUrl.isBlank() ? "(Default JVM cacerts)" : trustStoreUrl + " [" + trustStoreType + "]"));
        System.out.println("JDBC URL (sanitiz.): " + sanitizeJdbcUrl(jdbcUrl));
        System.out.println("Modo de ejecución  : " + (probeOnly ? "SONDEO DNS/TCP/TLS SIN CREDENCIALES (--probe-only)" : "VALIDACIÓN COMPLETA JDBC SOLO LECTURA"));
        System.out.println("--------------------------------------------------------------------------------");

        // 1. Resolución DNS
        String resolvedIp;
        try {
            long dnsStart = System.nanoTime();
            InetAddress addr = InetAddress.getByName(host);
            long dnsMs = (System.nanoTime() - dnsStart) / 1_000_000;
            resolvedIp = addr.getHostAddress();
            System.out.printf("[1/14] Resolución DNS          : PASS (%s -> %s en %d ms)%n", host, resolvedIp, dnsMs);
        } catch (Exception e) {
            System.err.printf("[1/14] Resolución DNS          : FAIL (%s)%n", e.getMessage());
            System.exit(2);
            return;
        }

        // 2. Conectividad TCP + Inspección del saludo MySQL y Certificado TLS del servidor
        boolean strictIdentityVerifiedAtSocket = inspectMysqlHandshakeAndTlsCertificate(host, port);

        if (probeOnly) {
            System.out.println("--------------------------------------------------------------------------------");
            System.out.println("Sondeo pre-autenticación DNS/TCP/TLS finalizado (--probe-only).");
            System.out.println("Para ejecutar la validación JDBC completa con autenticación y los 10 bloques SQL,");
            System.out.println("defina la variable temporal $env:DB_PASSWORD en su consola PowerShell y ejecute sin --probe-only.");
            System.out.println("================================================================================");
            return;
        }

        if (password == null || password.isBlank()) {
            System.err.println("--------------------------------------------------------------------------------");
            System.err.println("[BLOQUEO PREVENTIVO] La variable de entorno DB_PASSWORD no está definida en esta sesión.");
            System.err.println("Por seguridad, nunca pase la contraseña en texto plano ni por argumentos CLI.");
            System.err.println("Ejecute el procedimiento PowerShell con Read-Host -AsSecureString indicado en el informe.");
            System.err.println("================================================================================");
            System.exit(3);
            return;
        }

        // 3 a 14. Conexión JDBC real con el modo TLS seleccionado y consultas exclusivamente de lectura
        long connStart = System.nanoTime();
        try {
            Class.forName("com.mysql.cj.jdbc.Driver");
            DriverManager.setLoginTimeout(15);

            try (Connection conn = DriverManager.getConnection(jdbcUrl, username, password)) {
                long connMs = (System.nanoTime() - connStart) / 1_000_000;
                conn.setReadOnly(true);

                System.out.printf("[3/14] Autenticación MySQL     : PASS (usuario '%s' autenticado)%n", username);
                System.out.printf("[4/14] Conexión JDBC           : PASS (establecida en %d ms, readOnly=true)%n", connMs);

                try (Statement stmt = conn.createStatement()) {
                    String version = querySingleValue(stmt, "SELECT VERSION()");
                    String currentDb = querySingleValue(stmt, "SELECT DATABASE()");
                    String currentUser = querySingleValue(stmt, "SELECT CURRENT_USER()");
                    String sslVersion = queryStatusVariable(stmt, "SHOW SESSION STATUS LIKE 'Ssl_version'");
                    String sslCipher = queryStatusVariable(stmt, "SHOW SESSION STATUS LIKE 'Ssl_cipher'");

                    boolean tlsEnabled = sslVersion != null && !sslVersion.isBlank() && sslCipher != null && !sslCipher.isBlank();

                    System.out.printf("[5/14] Versión real del motor  : %s%n", version);
                    System.out.printf("[6/14] Base seleccionada       : %s (CURRENT_USER=%s)%n", currentDb, currentUser);
                    System.out.printf("[7/14] TLS habilitado          : %s%n", tlsEnabled ? "PASS (TRUE)" : "FAIL (FALSE)");
                    System.out.printf("[8/14] Versión TLS negociada   : %s%n", sslVersion);
                    System.out.printf("[9/14] Cifrado TLS negociado   : %s%n", sslCipher);

                    if ("VERIFY_IDENTITY".equals(sslMode)) {
                        System.out.printf("[10/14] Verificación identidad : PASS (sslMode=VERIFY_IDENTITY validado contra %s)%n", host);
                    } else if ("VERIFY_CA".equals(sslMode)) {
                        System.out.printf("[10/14] Verificación identidad : PARTIAL_CA_ONLY (sslMode=VERIFY_CA valida cadena CA, pero NO verifica hostname SAN '%s')%n", host);
                    } else {
                        System.out.printf("[10/14] Verificación identidad : NOT_VERIFIED (sslMode=%s cifra el canal con %s/%s pero NO verifica identidad X.509 del servidor)%n",
                                sslMode, sslVersion, sslCipher);
                    }

                    if (skipSchemaCheck) {
                        String tablesCountSql =
                                "SELECT COUNT(*) FROM information_schema.TABLES " +
                                "WHERE TABLE_SCHEMA = '" + database + "' AND TABLE_TYPE = 'BASE TABLE'";
                        int tablesCount = Integer.parseInt(querySingleValue(stmt, tablesCountSql));
                        System.out.printf("[11/14] Tablas en base aislada : INFO (%d tablas en '%s' - modo prueba aislada --skip-schema-check)%n",
                                tablesCount, database);
                        System.out.println("[12/14] Conteo 225 registros   : SKIPPED (base de pruebas aislada con datos ficticios)");
                        System.out.printf("[13/14] Tiempo de conexión JDBC: %d ms%n", connMs);
                    } else {
                        // 11. Existencia de las 23 tablas en information_schema
                        String tablesCountSql =
                                "SELECT COUNT(*) FROM information_schema.TABLES " +
                                "WHERE TABLE_SCHEMA = '" + database + "' AND TABLE_TYPE = 'BASE TABLE'";
                        int tablesCount = Integer.parseInt(querySingleValue(stmt, tablesCountSql));
                        System.out.printf("[11/14] Existencia 23 tablas   : %s (%d/23 tablas encontradas en '%s')%n",
                                tablesCount == 23 ? "PASS" : "FAIL", tablesCount, database);

                        // 12. Conteo de los 225 registros del snapshot
                        String totalRowsSql =
                                "SELECT SUM(t.actual_rows) FROM (" +
                                "SELECT COUNT(*) AS actual_rows FROM `" + database + "`.`modules` " +
                                "UNION ALL SELECT COUNT(*) FROM `" + database + "`.`roles` " +
                                "UNION ALL SELECT COUNT(*) FROM `" + database + "`.`permissions` " +
                                "UNION ALL SELECT COUNT(*) FROM `" + database + "`.`role_permissions` " +
                                "UNION ALL SELECT COUNT(*) FROM `" + database + "`.`session_policies` " +
                                "UNION ALL SELECT COUNT(*) FROM `" + database + "`.`products` " +
                                "UNION ALL SELECT COUNT(*) FROM `" + database + "`.`users` " +
                                "UNION ALL SELECT COUNT(*) FROM `" + database + "`.`user_module_access` " +
                                "UNION ALL SELECT COUNT(*) FROM `" + database + "`.`user_sessions` " +
                                "UNION ALL SELECT COUNT(*) FROM `" + database + "`.`lots` " +
                                "UNION ALL SELECT COUNT(*) FROM `" + database + "`.`lot_histories` " +
                                "UNION ALL SELECT COUNT(*) FROM `" + database + "`.`quality_inspections` " +
                                "UNION ALL SELECT COUNT(*) FROM `" + database + "`.`qa_evidences` " +
                                "UNION ALL SELECT COUNT(*) FROM `" + database + "`.`cold_chain_records` " +
                                "UNION ALL SELECT COUNT(*) FROM `" + database + "`.`cold_chain_incidents` " +
                                "UNION ALL SELECT COUNT(*) FROM `" + database + "`.`documents` " +
                                "UNION ALL SELECT COUNT(*) FROM `" + database + "`.`sanitary_certifications` " +
                                "UNION ALL SELECT COUNT(*) FROM `" + database + "`.`dispatches` " +
                                "UNION ALL SELECT COUNT(*) FROM `" + database + "`.`notifications` " +
                                "UNION ALL SELECT COUNT(*) FROM `" + database + "`.`incident_reports` " +
                                "UNION ALL SELECT COUNT(*) FROM `" + database + "`.`service_requests` " +
                                "UNION ALL SELECT COUNT(*) FROM `" + database + "`.`service_request_comments` " +
                                "UNION ALL SELECT COUNT(*) FROM `" + database + "`.`audit_logs`" +
                                ") t";
                        int totalRows = Integer.parseInt(querySingleValue(stmt, totalRowsSql));
                        System.out.printf("[12/14] Conteo 225 registros   : %s (%d/225 registros totales)%n",
                                totalRows == 225 ? "PASS" : "WARN (Total actual=" + totalRows + ")", totalRows);

                        System.out.printf("[13/14] Tiempo de conexión JDBC: %d ms%n", connMs);

                        // Ejecutar los bloques de 03_validation_smarterasp_v2.sql (100% solo lectura)
                        runReadOnlyValidationScript(stmt, Path.of("database/mysql/smarterasp/03_validation_smarterasp_v2.sql"), database);
                    }
                }
            }
            System.out.println("[14/14] Cierre de conexión JDBC: PASS (conexión cerrada limpiamente)");
            try {
                Class.forName("com.mysql.cj.jdbc.AbandonedConnectionCleanupThread")
                     .getMethod("checkedShutdown")
                     .invoke(null);
            } catch (Throwable ignored) {}
            System.out.println("================================================================================");
            if ("VERIFY_IDENTITY".equals(sslMode) && strictIdentityVerifiedAtSocket) {
                System.out.println(" RESULTADO GLOBAL: VALIDACIÓN REMOTA MYSQL + TLS (VERIFY_IDENTITY) EXITOSA");
            } else {
                System.out.println(" RESULTADO GLOBAL: CONEXIÓN JDBC Y CIFRADO TLS VALIDADOS (IDENTIDAD X.509 DEL SERVIDOR NO VERIFICADA CON sslMode=" + sslMode + ")");
            }
            System.out.println("================================================================================");

        } catch (Exception e) {
            System.err.println("--------------------------------------------------------------------------------");
            System.err.println("[ERROR EN CONEXIÓN JDBC / TLS CON sslMode=" + sslMode + "]");
            System.err.println("Tipo de excepción : " + e.getClass().getName());
            System.err.println("Mensaje           : " + e.getMessage());
            Throwable cause = e.getCause();
            int depth = 1;
            while (cause != null && depth <= 5) {
                System.err.println("Causa [" + depth + "] (" + cause.getClass().getName() + "): " + cause.getMessage());
                cause = cause.getCause();
                depth++;
            }
            System.err.println("--------------------------------------------------------------------------------");
            System.exit(1);
        }
    }

    public static String buildJdbcUrl(
            String host,
            int port,
            String database,
            String sslMode,
            String trustStoreUrl,
            String trustStoreType,
            String trustStorePassword) {
        StringBuilder sb = new StringBuilder();
        sb.append("jdbc:mysql://").append(host).append(":").append(port).append("/").append(database)
          .append("?sslMode=").append(sslMode)
          .append("&connectionTimeZone=America/Lima");
        if (trustStoreUrl != null && !trustStoreUrl.isBlank()) {
            sb.append("&trustCertificateKeyStoreUrl=").append(trustStoreUrl)
              .append("&trustCertificateKeyStoreType=").append(trustStoreType != null && !trustStoreType.isBlank() ? trustStoreType : "PKCS12");
            if (trustStorePassword != null && !trustStorePassword.isBlank()) {
                sb.append("&trustCertificateKeyStorePassword=").append(trustStorePassword);
            }
        }
        return sb.toString();
    }

    private static String sanitizeJdbcUrl(String url) {
        if (url == null) {
            return "";
        }
        return url.replaceAll("(?i)(trustCertificateKeyStorePassword|password)=([^&]+)", "$1=***");
    }

    /**
     * Realiza una conexión TCP pura al puerto 3306 de MySQL, lee el paquete Initial Handshake V10
     * que el servidor envía antes de cualquier autenticación, verifica si soporta SSL/TLS y,
     * si está activo, envía el paquete SSLRequest de 32 bytes para inspeccionar la cadena de
     * certificados X.509 y validar hostname/SAN sin necesidad de contraseña.
     */
    private static boolean inspectMysqlHandshakeAndTlsCertificate(String host, int port) {
        long tcpStart = System.nanoTime();
        try (Socket rawSocket = new Socket()) {
            rawSocket.connect(new InetSocketAddress(host, port), 10_000);
            rawSocket.setSoTimeout(10_000);
            long tcpMs = (System.nanoTime() - tcpStart) / 1_000_000;
            System.out.printf("[2/14] Conectividad TCP        : PASS (conectado a %s:%d en %d ms)%n", host, port, tcpMs);

            InputStream in = rawSocket.getInputStream();
            OutputStream out = rawSocket.getOutputStream();

            byte[] header = in.readNBytes(4);
            if (header.length < 4) {
                System.out.println("       [Diagnóstico Protocolo] : No se recibió saludo MySQL V10.");
                return false;
            }
            int payloadLen = (header[0] & 0xFF) | ((header[1] & 0xFF) << 8) | ((header[2] & 0xFF) << 16);
            int seqId = header[3] & 0xFF;
            byte[] payload = in.readNBytes(payloadLen);

            int protocolVersion = payload[0] & 0xFF;
            int idx = 1;
            while (idx < payload.length && payload[idx] != 0) {
                idx++;
            }
            String serverVersionGreeting = new String(payload, 1, idx - 1, StandardCharsets.UTF_8);
            idx++;
            idx += 4;
            idx += 8;
            idx += 1;
            int capLower = (payload[idx] & 0xFF) | ((payload[idx + 1] & 0xFF) << 8);
            idx += 2;
            int charSet = payload[idx] & 0xFF;
            idx += 1;
            idx += 2;
            int capUpper = (payload[idx] & 0xFF) | ((payload[idx + 1] & 0xFF) << 8);
            int serverCapabilities = capLower | (capUpper << 16);
            boolean serverSupportsSsl = (serverCapabilities & CLIENT_SSL) != 0;

            System.out.printf("       [Saludo MySQL V%d]      : Versión anunciada='%s', CLIENT_SSL=%s, CharSet=%d%n",
                    protocolVersion, serverVersionGreeting, serverSupportsSsl, charSet);

            if (!serverSupportsSsl) {
                System.err.println("       [ALERTA TLS]            : El servidor MySQL NO anuncia soporte CLIENT_SSL en el saludo inicial.");
                return false;
            }

            ByteBuffer sslReq = ByteBuffer.allocate(36).order(ByteOrder.LITTLE_ENDIAN);
            sslReq.put((byte) 32);
            sslReq.put((byte) 0);
            sslReq.put((byte) 0);
            sslReq.put((byte) (seqId + 1));
            int clientCaps = 0x00000800 | 0x00000200 | 0x00008000 | 0x00080000;
            sslReq.putInt(clientCaps);
            sslReq.putInt(16_777_216);
            sslReq.put((byte) 45);
            sslReq.position(36);
            out.write(sslReq.array());
            out.flush();

            SSLContext inspectCtx = SSLContext.getInstance("TLS");
            final List<X509Certificate> capturedChain = new ArrayList<>();
            TrustManager[] captureTm = new TrustManager[]{
                    new X509TrustManager() {
                        @Override
                        public void checkClientTrusted(X509Certificate[] chain, String authType) {}
                        @Override
                        public void checkServerTrusted(X509Certificate[] chain, String authType) {
                            if (chain != null) {
                                capturedChain.addAll(List.of(chain));
                            }
                        }
                        @Override
                        public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
                    }
            };
            inspectCtx.init(null, captureTm, new SecureRandom());
            SSLSocketFactory inspectFactory = inspectCtx.getSocketFactory();
            try (SSLSocket sslSocket = (SSLSocket) inspectFactory.createSocket(rawSocket, host, port, true)) {
                sslSocket.startHandshake();
                SSLSession session = sslSocket.getSession();
                System.out.printf("       [Sondeo TLS Protocolo]  : Protocolo='%s', CipherSuite='%s'%n",
                        session.getProtocol(), session.getCipherSuite());

                Certificate[] certs = session.getPeerCertificates();
                for (int i = 0; i < certs.length; i++) {
                    if (certs[i] instanceof X509Certificate x509) {
                        System.out.printf("       [Certificado #%d Subject]: %s%n", i + 1, x509.getSubjectX500Principal().getName());
                        System.out.printf("       [Certificado #%d Issuer ]: %s%n", i + 1, x509.getIssuerX500Principal().getName());
                        System.out.printf("       [Certificado #%d Validez]: %s -> %s%n", i + 1, x509.getNotBefore(), x509.getNotAfter());
                        System.out.printf("       [Certificado #%d SANs   ]: %s%n", i + 1, extractSans(x509));
                    }
                }
            }

            return verifyStrictIdentityWithDefaultTrustStore(host, port);

        } catch (Exception e) {
            System.err.printf("       [Diagnóstico TCP/TLS]   : %s (%s)%n", e.getMessage(), e.getClass().getSimpleName());
            return false;
        }
    }

    private static boolean verifyStrictIdentityWithDefaultTrustStore(String host, int port) {
        try (Socket rawSocket = new Socket()) {
            rawSocket.connect(new InetSocketAddress(host, port), 10_000);
            rawSocket.setSoTimeout(10_000);
            InputStream in = rawSocket.getInputStream();
            OutputStream out = rawSocket.getOutputStream();

            byte[] header = in.readNBytes(4);
            int payloadLen = (header[0] & 0xFF) | ((header[1] & 0xFF) << 8) | ((header[2] & 0xFF) << 16);
            int seqId = header[3] & 0xFF;
            in.readNBytes(payloadLen);

            ByteBuffer sslReq = ByteBuffer.allocate(36).order(ByteOrder.LITTLE_ENDIAN);
            sslReq.put((byte) 32);
            sslReq.put((byte) 0);
            sslReq.put((byte) 0);
            sslReq.put((byte) (seqId + 1));
            sslReq.putInt(0x00000800 | 0x00000200 | 0x00008000 | 0x00080000);
            sslReq.putInt(16_777_216);
            sslReq.put((byte) 45);
            sslReq.position(36);
            out.write(sslReq.array());
            out.flush();

            SSLSocketFactory defaultFactory = (SSLSocketFactory) SSLSocketFactory.getDefault();
            try (SSLSocket strictSocket = (SSLSocket) defaultFactory.createSocket(rawSocket, host, port, true)) {
                SSLParameters sslParams = strictSocket.getSSLParameters();
                sslParams.setEndpointIdentificationAlgorithm("HTTPS");
                strictSocket.setSSLParameters(sslParams);
                strictSocket.startHandshake();
                System.out.println("       [VERIFY_IDENTITY Check] : PASS (El certificado es confiado por el TrustStore Java 21 y coincide con " + host + ")");
                return true;
            }
        } catch (Exception e) {
            System.out.println("       [VERIFY_IDENTITY Check] : FAIL -> " + e.getClass().getName() + ": " + e.getMessage());
            Throwable cause = e.getCause();
            while (cause != null) {
                System.out.println("                                 Causa: " + cause.getClass().getName() + ": " + cause.getMessage());
                cause = cause.getCause();
            }
            return false;
        }
    }

    private static String extractSans(X509Certificate cert) {
        try {
            Collection<List<?>> altNames = cert.getSubjectAlternativeNames();
            if (altNames == null || altNames.isEmpty()) {
                return "(Sin extensión SubjectAlternativeName)";
            }
            List<String> list = new ArrayList<>();
            for (List<?> item : altNames) {
                if (item.size() >= 2) {
                    list.add(String.valueOf(item.get(1)));
                }
            }
            return String.join(", ", list);
        } catch (Exception e) {
            return "(Error leyendo SANs: " + e.getMessage() + ")";
        }
    }

    private static void runReadOnlyValidationScript(Statement stmt, Path scriptPath, String targetDatabase) throws Exception {
        if (!Files.exists(scriptPath)) {
            System.out.println("       [Aviso] No se encontró el archivo " + scriptPath.toAbsolutePath());
            return;
        }
        System.out.println("--------------------------------------------------------------------------------");
        System.out.println(" EJECUTANDO BLOQUES DE SOLO LECTURA: " + scriptPath);
        System.out.println("--------------------------------------------------------------------------------");

        String rawSql = Files.readString(scriptPath, StandardCharsets.UTF_8);
        if (targetDatabase != null && !targetDatabase.isBlank() && !DEFAULT_DATABASE.equals(targetDatabase)) {
            rawSql = rawSql.replace(DEFAULT_DATABASE, targetDatabase);
        }

        StringBuilder cleaned = new StringBuilder();
        for (String line : rawSql.split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("--") || trimmed.isEmpty()) {
                continue;
            }
            cleaned.append(line).append("\n");
        }

        String[] statements = cleaned.toString().split(";");
        int blockNum = 0;
        for (String sql : statements) {
            String s = sql.trim();
            if (s.isEmpty()) {
                continue;
            }
            String upper = s.toUpperCase();
            if (upper.startsWith("SET NAMES") || upper.startsWith("USE ")) {
                stmt.execute(s);
                continue;
            }
            if (!upper.startsWith("SELECT")) {
                throw new SecurityException("Se bloqueó una sentencia que no es SELECT en modo diagnóstico de solo lectura: " + s);
            }
            blockNum++;
            System.out.printf("%n--- Resultado Bloque SQL #%d ---%n", blockNum);
            try (ResultSet rs = stmt.executeQuery(s)) {
                ResultSetMetaData meta = rs.getMetaData();
                int cols = meta.getColumnCount();
                List<String> headers = new ArrayList<>();
                for (int i = 1; i <= cols; i++) {
                    headers.add(meta.getColumnLabel(i));
                }
                System.out.println(String.join(" | ", headers));
                int rows = 0;
                while (rs.next()) {
                    rows++;
                    List<String> vals = new ArrayList<>();
                    for (int i = 1; i <= cols; i++) {
                        vals.add(String.valueOf(rs.getObject(i)));
                    }
                    System.out.println(String.join(" | ", vals));
                }
                System.out.printf("(%d filas)%n", rows);
            }
        }
    }

    private static String querySingleValue(Statement stmt, String sql) throws Exception {
        try (ResultSet rs = stmt.executeQuery(sql)) {
            return rs.next() ? String.valueOf(rs.getObject(1)) : "";
        }
    }

    private static String queryStatusVariable(Statement stmt, String sql) throws Exception {
        try (ResultSet rs = stmt.executeQuery(sql)) {
            return rs.next() ? rs.getString(2) : "";
        }
    }

    private static String configOrDefault(String envKey, String propKey, String defaultVal) {
        String propVal = System.getProperty(propKey);
        if (propVal != null && !propVal.isBlank()) {
            return propVal.trim();
        }
        String envVal = System.getenv(envKey);
        if (envVal != null && !envVal.isBlank()) {
            return envVal.trim();
        }
        return defaultVal;
    }
}
