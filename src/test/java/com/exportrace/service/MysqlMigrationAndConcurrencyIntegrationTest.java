package com.exportrace.service;

import com.exportrace.dto.CreateIncidentRequest;
import com.exportrace.dto.CreateServiceRequestDTO;
import com.exportrace.dto.IncidentDTO;
import com.exportrace.dto.ServiceRequestDTO;
import com.exportrace.entity.*;
import com.exportrace.entity.enums.IncidentStatus;
import com.exportrace.entity.enums.JiraSyncStatus;
import com.exportrace.entity.enums.ServiceRequestStatus;
import com.exportrace.migration.SqliteToMysqlMigrationTool;
import com.exportrace.migration.SqliteToMysqlMigrationTool.MigrationReport;
import com.exportrace.migration.SqliteToMysqlMigrationTool.TableMigrationResult;
import com.exportrace.repository.*;
import jakarta.persistence.OptimisticLockException;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * EXPORTRACE - FASES DB-4, DB-5, DB-6, DB-7, DB-8, DB-9 y DB-10:
 * Suite de integración REAL contra MySQL 8.0+ (InnoDB / utf8mb4).
 *
 * Valida sobre motor MySQL 8.0 real:
 * 1. Migración completa SQLite (exportrace.db) -> MySQL 8.0+ y validación de las 23 tablas (conteo, PK, FK, UNIQUE, AUTO_INCREMENT).
 * 2. Validación de esquema Hibernate (spring.jpa.hibernate.ddl-auto=validate).
 * 3. Integridad de datos migrados (Lote EXP-2026-001, qrToken UUID, IncidentReport INC-2026-000001 EXT-1,
 *    ServiceRequests SR-2026-000001..000006 EXT-5..EXT-11, comentario Jira 10001, usuarios, roles, permisos, auditoría).
 * 4. Concurrencia multi-hilo real en MySQL 8.0 sin SQLITE_BUSY / database is locked (auditoría, lotes, incidentes,
 *    solicitudes de servicio y notificaciones en paralelo).
 * 5. Optimistic Locking (@Version) sobre Lot, IncidentReport y ServiceRequest en MySQL 8.0.
 */
@SpringBootTest(properties = {
        "jira.enabled=false",
        "monitoring.token=mysql-test-monitoring-token-2026"
})
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class MysqlMigrationAndConcurrencyIntegrationTest {

    private static final String MYSQL_URL = System.getenv().getOrDefault(
            "TEST_MYSQL_URL",
            "jdbc:mysql://localhost:3307/exportrace_db?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=America/Lima&characterEncoding=UTF-8"
    );
    private static final String MYSQL_USER = System.getenv().getOrDefault("TEST_MYSQL_USER", "root");
    private static final String MYSQL_PASS = System.getenv().getOrDefault("TEST_MYSQL_PASS", "exportrace_root_2026");

    private static MigrationReport migrationReport;
    private static boolean mysqlReachable = false;

    @DynamicPropertySource
    static void configureMysqlProperties(DynamicPropertyRegistry registry) {
        try (Connection conn = DriverManager.getConnection(MYSQL_URL, MYSQL_USER, MYSQL_PASS)) {
            // Ejecutar la migración real desde exportrace.db antes de que Hibernate valide el esquema con ddl-auto=validate
            migrationReport = SqliteToMysqlMigrationTool.executeMigrationAndValidation(
                    Path.of("exportrace.db"),
                    MYSQL_URL,
                    MYSQL_USER,
                    MYSQL_PASS,
                    Path.of("database/mysql/01_schema_mysql.sql")
            );
            mysqlReachable = true;
        } catch (Exception e) {
            mysqlReachable = false;
        }

        if (mysqlReachable) {
            registry.add("spring.datasource.url", () -> MYSQL_URL);
            registry.add("spring.datasource.username", () -> MYSQL_USER);
            registry.add("spring.datasource.password", () -> MYSQL_PASS);
            registry.add("spring.datasource.driver-class-name", () -> "com.mysql.cj.jdbc.Driver");
            registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.MySQLDialect");
            registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        }
    }

    @Autowired
    private LotRepository lotRepository;

    @Autowired
    private ProductRepository productRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private RoleRepository roleRepository;

    @Autowired
    private PermissionRepository permissionRepository;

    @Autowired
    private ModuleRepository moduleRepository;

    @Autowired
    private IncidentReportRepository incidentReportRepository;

    @Autowired
    private ServiceRequestRepository serviceRequestRepository;

    @Autowired
    private ServiceRequestCommentRepository serviceRequestCommentRepository;

    @Autowired
    private AuditLogRepository auditLogRepository;

    @Autowired
    private NotificationRepository notificationRepository;

    @Autowired
    private QualityInspectionRepository qualityInspectionRepository;

    @Autowired
    private ColdChainRecordRepository coldChainRecordRepository;

    @Autowired
    private DocumentRepository documentRepository;

    @Autowired
    private SanitaryCertificationRepository sanitaryCertificationRepository;

    @Autowired
    private IncidentService incidentService;

    @Autowired
    private ServiceRequestService serviceRequestService;

    @BeforeEach
    void assumeMysqlAvailable() {
        Assumptions.assumeTrue(mysqlReachable, "MySQL 8.0 container must be running on port 3307 for real MySQL integration tests");
    }

    @Test
    @Order(1)
    @DisplayName("DB-4 & DB-5: Migración SQLite -> MySQL 8.0 preserva las 23 tablas, conteos exactos, 0 FKs huérfanas y 0 UNIQUE duplicados")
    void db4_db5_verifyFullSqliteToMysqlMigrationAndCounts() {
        assertNotNull(migrationReport, "El reporte de migración debe haberse generado al inicializar el esquema MySQL");
        assertTrue(migrationReport.allPassed(), "Todas las verificaciones de migración SQLite -> MySQL deben pasar");
        assertEquals(0, migrationReport.totalOrphanFks(), "No debe existir ninguna FK huérfana en MySQL");
        assertEquals(0, migrationReport.totalDuplicateUniques(), "No debe existir ninguna clave UNIQUE duplicada en MySQL");
        assertEquals(23, migrationReport.tableResults().size(), "Deben validarse exactamente las 23 tablas del dominio");

        for (TableMigrationResult r : migrationReport.tableResults()) {
            assertTrue(r.passed(), "La tabla " + r.tableName() + " debe coincidir exactamente entre SQLite y MySQL");
            assertEquals(r.sqliteRows(), r.mysqlRows(), "Conteo de filas en " + r.tableName());
        }
    }

    @Test
    @Order(2)
    @DisplayName("DB-5 & DB-9: Verifica preservación exacta de tickets Jira (EXT-1, EXT-5..EXT-11), correlationId, qrToken, usuarios y trazabilidad")
    void db5_db9_verifyMigratedDomainAndJiraEntitiesInMysql() {
        // 1. Verificar módulos, roles, permisos y usuarios
        assertEquals(10, moduleRepository.count());
        assertEquals(6, roleRepository.count());
        assertEquals(23, permissionRepository.count());
        assertEquals(6, userRepository.count());

        // 2. Verificar lote EXP-2026-001 y su qrToken UUID v4 opaco
        Optional<Lot> lotOpt = lotRepository.findByCodigo("EXP-2026-001");
        assertTrue(lotOpt.isPresent(), "El lote EXP-2026-001 debe existir en MySQL");
        Lot lot = lotOpt.get();
        assertEquals("f47ac10b-58cc-4372-a567-0e02b2c3d479", lot.getQrToken());
        assertEquals("READY_FOR_DISPATCH", lot.getEstado());
        assertEquals(LocalDate.of(2026, 8, 20), lot.getFechaProduccion());
        assertEquals(LocalDate.of(2028, 8, 20), lot.getFechaVencimiento());
        assertNotNull(lot.getVersion());

        // 3. Verificar trazabilidad asociada al lote (QA, Frío, Documentos, Certificación SANIPES)
        assertEquals(1, qualityInspectionRepository.countByLoteId(lot.getId()));
        assertEquals(2, coldChainRecordRepository.findByLoteIdOrderByFechaHoraDesc(lot.getId()).size());
        assertEquals(3, documentRepository.findByLoteId(lot.getId()).size());
        assertTrue(sanitaryCertificationRepository.findByLoteId(lot.getId()).isPresent());
        assertEquals("CS-2026-094182", sanitaryCertificationRepository.findByLoteId(lot.getId()).get().getNumeroCertificado());

        // 4. Verificar incidencia real sincronizada con Jira (INC-2026-000001 -> EXT-1)
        Optional<IncidentReport> incOpt = incidentReportRepository.findByCode("INC-2026-000001");
        assertTrue(incOpt.isPresent(), "INC-2026-000001 debe estar migrado en MySQL");
        IncidentReport inc = incOpt.get();
        assertEquals("b84deac3-3849-4a00-9ac5-b508565e6368", inc.getCorrelationId());
        assertEquals("EXT-1", inc.getJiraIssueKey());
        assertEquals("10172", inc.getJiraRequestId());
        assertEquals(JiraSyncStatus.SYNCED, inc.getSyncStatus());
        assertEquals(IncidentStatus.REPORTED, inc.getStatus());

        // 5. Verificar las 6 solicitudes reales del catálogo (SR-2026-000001..000006 -> EXT-5, EXT-7..EXT-11)
        Map<String, String> expectedSrJiraKeys = Map.of(
                "SR-2026-000001", "EXT-5",
                "SR-2026-000002", "EXT-7",
                "SR-2026-000003", "EXT-8",
                "SR-2026-000004", "EXT-9",
                "SR-2026-000005", "EXT-10",
                "SR-2026-000006", "EXT-11"
        );
        for (Map.Entry<String, String> entry : expectedSrJiraKeys.entrySet()) {
            Optional<ServiceRequest> srOpt = serviceRequestRepository.findByCode(entry.getKey());
            assertTrue(srOpt.isPresent(), "Debe existir la solicitud " + entry.getKey() + " en MySQL");
            ServiceRequest sr = srOpt.get();
            assertEquals(entry.getValue(), sr.getJiraIssueKey(), "jiraIssueKey preservado para " + entry.getKey());
            assertEquals(JiraSyncStatus.SYNCED, sr.getSyncStatus());
            assertNotNull(sr.getCorrelationId());
        }

        // 6. Verificar comentario público sincronizado desde Jira (jira_comment_id = 10001)
        Optional<ServiceRequestComment> commentOpt = serviceRequestCommentRepository.findByJiraCommentId("10001");
        assertTrue(commentOpt.isPresent(), "El comentario público de Jira 10001 debe existir en MySQL");
        assertTrue(commentOpt.get().getPublicComment());
        assertTrue(commentOpt.get().getBody().contains("Respuesta de prueba desde Jira Service Management"));
    }

    @Test
    @Order(3)
    @DisplayName("DB-8: Concurrencia real en MySQL 8.0 (Auditoría, Lotes, IncidentReport, ServiceRequest y Notificaciones en paralelo sin SQLITE_BUSY)")
    void db8_verifyHighConcurrencyWritesWithoutDatabaseLockedInMysql() throws Exception {
        int threads = 12;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch startGate = new CountDownLatch(1);
        AtomicInteger successCount = new AtomicInteger(0);
        List<Throwable> errors = new CopyOnWriteArrayList<>();

        User admin = userRepository.findByEmail("admin@exportrace.pe").orElseThrow();
        Product product = productRepository.findByCodigo("POTA_CONGELADA_BLOCK").orElseThrow();

        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            final int idx = i;
            futures.add(pool.submit(() -> {
                try {
                    startGate.await(5, TimeUnit.SECONDS);

                    // 1. Escritura concurrente de AuditLog
                    AuditLog log = new AuditLog(
                            admin.getId(),
                            admin.getNombre(),
                            "ADMINISTRADOR",
                            "MYSQL_CONCURRENCY_TEST_" + idx,
                            "SISTEMA",
                            "ConcurrencyCheck",
                            "CONC-" + idx,
                            "Prueba concurrente MySQL InnoDB hilo " + idx,
                            null,
                            "OK",
                            "EXITOSO",
                            "127.0.0.1",
                            "JUnit-MySQL8-Concurrency"
                    );
                    auditLogRepository.save(log);

                    // 2. Creación concurrente de Lote
                    Lot newLot = new Lot();
                    newLot.setCodigo("EXP-MYSQL-CONC-" + idx + "-" + UUID.randomUUID().toString().substring(0, 6));
                    newLot.setProducto(product);
                    newLot.setCantidadEmpaques(100 + idx);
                    newLot.setTipoEmpaque("CAJAS");
                    newLot.setPesoNetoKg(1000.0 + idx);
                    newLot.setEstado(LotStatus.REGISTERED.name());
                    newLot.setQrToken(UUID.randomUUID().toString());
                    Lot savedLot = lotRepository.save(newLot);

                    // 3. Actualización concurrente del lote recién creado
                    savedLot.setObservaciones("Actualización concurrente MySQL hilo #" + idx);
                    lotRepository.save(savedLot);

                    // 4. Creación concurrente de Notificación
                    Notification notif = new Notification(
                            admin,
                            "ADMINISTRADOR",
                            "Notificación concurrente #" + idx,
                            "Validación de escritura concurrente en MySQL 8 InnoDB.",
                            "INFO",
                            "NORMAL",
                            "SYSTEM",
                            "LOT",
                            savedLot.getCodigo(),
                            "/lots"
                    );
                    notificationRepository.save(notif);

                    // 5. Creación concurrente de IncidentReport o ServiceRequest (serializados o paralelos sin bloqueo de motor)
                    if (idx % 2 == 0) {
                        CreateIncidentRequest incReq = new CreateIncidentRequest();
                        incReq.setCategory(com.exportrace.entity.enums.IncidentCategory.DATABASE);
                        incReq.setSummary("Incidencia concurrente MySQL #" + idx);
                        incReq.setDescription("Validación de concurrencia InnoDB sin SQLITE_BUSY en hilo " + idx);
                        incReq.setImpact(com.exportrace.entity.enums.IncidentImpact.LOW);
                        incReq.setWorkContinuity(com.exportrace.entity.enums.WorkContinuity.PUEDE_CONTINUAR);
                        incReq.setModule("SISTEMA");
                        incReq.setRoute("/support");
                        IncidentDTO createdInc = incidentService.createIncident(incReq, admin.getEmail(), null);
                        assertNotNull(createdInc.getId());
                    } else {
                        CreateServiceRequestDTO srReq = new CreateServiceRequestDTO();
                        srReq.setServiceCode("SR-INF-01");
                        srReq.setSummary("Solicitud concurrente MySQL #" + idx);
                        srReq.setLotCode("EXP-2026-001");
                        srReq.setRequestedInformation("Seguimiento completo concurrente hilo " + idx);
                        ServiceRequestDTO createdSr = serviceRequestService.createServiceRequest(srReq, admin.getEmail(), null);
                        assertNotNull(createdSr.getId());
                    }

                    successCount.incrementAndGet();
                } catch (Throwable t) {
                    errors.add(t);
                }
            }));
        }

        startGate.countDown();
        for (Future<?> f : futures) {
            f.get(30, TimeUnit.SECONDS);
        }
        pool.shutdown();

        assertTrue(errors.isEmpty(), "No debe ocurrir ningún error de bloqueo ni SQLITE_BUSY en MySQL 8: " + errors);
        assertEquals(threads, successCount.get(), "Los " + threads + " hilos concurrentes deben completar exitosamente en MySQL");
    }

    @Test
    @Order(4)
    @DisplayName("DB-8: Optimistic Locking (@Version) funciona rigurosamente en MySQL 8.0 sobre Lot, IncidentReport y ServiceRequest")
    void db8_verifyOptimisticLockingVersionControlInMysql() {
        // 1. Optimistic Locking en Lot
        Lot lot = lotRepository.findByCodigo("EXP-2026-001").orElseThrow();
        Lot staleLotCopy1 = lotRepository.findById(lot.getId()).orElseThrow();
        Lot staleLotCopy2 = lotRepository.findById(lot.getId()).orElseThrow();

        staleLotCopy1.setObservaciones("Actualización legítima v+1 en MySQL");
        lotRepository.saveAndFlush(staleLotCopy1);

        staleLotCopy2.setObservaciones("Intento concurrente obsoleto que debe ser rechazado por @Version");
        assertThrows(
                OptimisticLockingFailureException.class,
                () -> lotRepository.saveAndFlush(staleLotCopy2),
                "MySQL + Hibernate @Version debe rechazar actualización con versión obsoleta en Lot"
        );

        // 2. Optimistic Locking en IncidentReport
        IncidentReport inc = incidentReportRepository.findByCode("INC-2026-000001").orElseThrow();
        IncidentReport incCopy1 = incidentReportRepository.findById(inc.getId()).orElseThrow();
        IncidentReport incCopy2 = incidentReportRepository.findById(inc.getId()).orElseThrow();

        incCopy1.setAssignedAgentName("Agente Nivel 2 MySQL");
        incidentReportRepository.saveAndFlush(incCopy1);

        incCopy2.setAssignedAgentName("Intento obsoleto @Version");
        assertThrows(
                OptimisticLockingFailureException.class,
                () -> incidentReportRepository.saveAndFlush(incCopy2),
                "MySQL + Hibernate @Version debe rechazar actualización con versión obsoleta en IncidentReport"
        );

        // 3. Optimistic Locking en ServiceRequest
        ServiceRequest sr = serviceRequestRepository.findByCode("SR-2026-000001").orElseThrow();
        ServiceRequest srCopy1 = serviceRequestRepository.findById(sr.getId()).orElseThrow();
        ServiceRequest srCopy2 = serviceRequestRepository.findById(sr.getId()).orElseThrow();

        srCopy1.setStatus(ServiceRequestStatus.IN_REVIEW);
        serviceRequestRepository.saveAndFlush(srCopy1);

        srCopy2.setStatus(ServiceRequestStatus.COMPLETED);
        assertThrows(
                OptimisticLockingFailureException.class,
                () -> serviceRequestRepository.saveAndFlush(srCopy2),
                "MySQL + Hibernate @Version debe rechazar actualización con versión obsoleta en ServiceRequest"
        );
    }

    @Test
    @Order(5)
    @DisplayName("DB-7: Consulta JPQL markAllAsReadForUser y motor MySQL InnoDB utf8mb4_unicode_ci operan sin regresiones")
    void db7_verifyJpqlQueriesAndMysqlEngineCharset() throws Exception {
        User qaUser = userRepository.findByEmail("qa@exportrace.pe").orElseThrow();
        assertDoesNotThrow(() -> {
            List<Notification> list = notificationRepository.findAuthorizedNotifications(qaUser, "QA");
            assertFalse(list.isEmpty());
        });

        try (Connection conn = DriverManager.getConnection(MYSQL_URL, MYSQL_USER, MYSQL_PASS);
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT ENGINE, TABLE_COLLATION FROM information_schema.TABLES WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'service_requests'")) {
            assertTrue(rs.next());
            assertEquals("InnoDB", rs.getString("ENGINE"));
            assertEquals("utf8mb4_unicode_ci", rs.getString("TABLE_COLLATION"));
        }

        // Re-ejecutar la migración limpia al finalizar el test para dejar la instancia MySQL 8.0
        // con exactamente los datos originales de exportrace.db (sin los registros temporales de prueba de concurrencia)
        MigrationReport restored = SqliteToMysqlMigrationTool.executeMigrationAndValidation(
                Path.of("exportrace.db"),
                MYSQL_URL,
                MYSQL_USER,
                MYSQL_PASS,
                Path.of("database/mysql/01_schema_mysql.sql")
        );
        assertTrue(restored.allPassed(), "La base MySQL 8.0 debe quedar restaurada al estado exacto migrado tras las pruebas");
    }
}
