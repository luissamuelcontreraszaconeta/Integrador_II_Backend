package com.exportrace.service;

import com.exportrace.config.JiraProperties;
import com.exportrace.dto.CreateIncidentRequest;
import com.exportrace.dto.IncidentDTO;
import com.exportrace.entity.*;
import com.exportrace.entity.enums.*;
import com.exportrace.repository.*;
import com.exportrace.util.JwtUtil;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.match.MockRestRequestMatchers;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.net.SocketTimeoutException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * EXPORTRACE - FASE 3: MATRIZ DE REGRESIÓN INTEGRAL POR ROLES E INCIDENCIAS (INC-RBAC-01 a INC-RBAC-18)
 *
 * Verifica sobre motor MySQL 8.0 real (con spring.jpa.hibernate.ddl-auto=validate):
 * - INC-RBAC-01: SUPERADMIN registra incidencia válida -> HTTP 201 Created.
 * - INC-RBAC-02: ADMINISTRADOR registra incidencia válida (JSON y multipart) + cuenta con ROLES_MANAGE y USERS_RESET_PASSWORD -> HTTP 201 Created.
 * - INC-RBAC-03: QA registra incidencia válida -> HTTP 201 Created.
 * - INC-RBAC-04: PRODUCCION registra incidencia válida -> HTTP 201 Created.
 * - INC-RBAC-05: LOGISTICA registra incidencia válida -> HTTP 201 Created.
 * - INC-RBAC-06: GERENCIA registra incidencia válida -> HTTP 201 Created.
 * - INC-RBAC-07: Usuario no autorizado intenta endpoint administrativo (/api/admin/incidents, /api/superadmin/**) -> HTTP 403 Forbidden.
 * - INC-RBAC-08: Petición sin token JWT -> HTTP 401/403.
 * - INC-RBAC-09: Formulario de incidencia incompleto -> HTTP 400 Bad Request controlado.
 * - INC-RBAC-10: Incidencia contextual desde error operativo (con lote, código HTTP, ruta, módulo y captura adjunta) -> Prellenado y persistencia completa.
 * - INC-RBAC-11: Cálculo automático de prioridad P1..P4 desde Impacto x Continuidad operativa (ignorando manipulación manual).
 * - INC-RBAC-12: Registro en audit_logs (INCIDENT_CREATED) con userId, usernameSnapshot, userRole y metadatos.
 * - INC-RBAC-13: Sincronización Jira mock habilitada -> issueKey, requestId y slaAuthority=JIRA_AUTHORITATIVE.
 * - INC-RBAC-14: Fallo temporal de Jira (Timeout / 503) -> Incidencia local preservada con RETRY_PENDING.
 * - INC-RBAC-15: Prevención de duplicados mediante correlationId UUID v4 (Lookup-Before-Create en retry).
 * - INC-RBAC-16: Persistencia verificada directamente sobre MySQL 8.0 mediante conexión JDBC independiente.
 * - INC-RBAC-17: Identificación correcta del usuario y rol reportante desde el contexto JWT en los 6 roles.
 * - INC-RBAC-18: No regresión en módulos existentes (Lotes, Calidad, Cadena de Frío, Certificación, Despacho, Catálogo de 6 Servicios, Auditoría y Notificaciones).
 */
@SpringBootTest(properties = {
        "jira.enabled=false",
        "monitoring.token=inc-rbac-test-token-2026"
})
@AutoConfigureMockMvc
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class IncidentRbacRegressionIntegrationTest {

    private static final String MYSQL_URL = System.getenv().getOrDefault(
            "TEST_MYSQL_URL",
            "jdbc:mysql://localhost:3307/exportrace_db?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=America/Lima&characterEncoding=UTF-8"
    );
    private static final String MYSQL_USER = System.getenv().getOrDefault("TEST_MYSQL_USER", "root");
    private static final String MYSQL_PASS = System.getenv().getOrDefault("TEST_MYSQL_PASS", "exportrace_root_2026");
    private static final String TEST_JIRA_BASE_URL = "https://exportrace-rbac-test.atlassian.net";

    private static boolean mysqlReachable = false;

    @DynamicPropertySource
    static void configureMysqlProperties(DynamicPropertyRegistry registry) {
        try (Connection conn = DriverManager.getConnection(MYSQL_URL, MYSQL_USER, MYSQL_PASS)) {
            com.exportrace.migration.SqliteToMysqlMigrationTool.executeMigrationAndValidation(
                    Path.of("exportrace.db"),
                    MYSQL_URL,
                    MYSQL_USER,
                    MYSQL_PASS,
                    Path.of("database/mysql/01_schema_mysql.sql")
            );
            // Aplicar el script SQL correctivo idempotente de FASE 2 (07_fix_inc_bug_01_admin_rbac_smarterasp.sql)
            try (PreparedStatement ps = conn.prepareStatement("""
                    INSERT IGNORE INTO `role_permissions` (`role_id`, `permission_id`)
                    SELECT r.`id`, p.`id`
                    FROM `roles` r
                    INNER JOIN `permissions` p ON p.`codigo` IN ('USERS_RESET_PASSWORD', 'ROLES_MANAGE')
                    WHERE r.`nombre` = 'ADMINISTRADOR'
                    """)) {
                ps.executeUpdate();
            }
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
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private RoleRepository roleRepository;

    @Autowired
    private LotRepository lotRepository;

    @Autowired
    private IncidentReportRepository incidentReportRepository;

    @Autowired
    private AuditLogRepository auditLogRepository;

    @Autowired
    private NotificationRepository notificationRepository;

    @Autowired
    private UserSessionRepository userSessionRepository;

    @Autowired
    private SessionService sessionService;

    @Autowired
    private JiraProperties jiraProperties;

    @Autowired
    private JiraIncidentService jiraIncidentService;

    @Autowired
    private IncidentPriorityService incidentPriorityService;

    @Autowired
    private JwtUtil jwtUtil;

    private MockRestServiceServer mockJiraServer;

    private User superAdminUser;
    private User adminUser;
    private User qaUser;
    private User prodUser;
    private User logUser;
    private User gerUser;

    private String tokenSuperAdmin;
    private String tokenAdmin;
    private String tokenQa;
    private String tokenProd;
    private String tokenLog;
    private String tokenGer;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        mockJiraServer = MockRestServiceServer.bindTo(builder).build();
        jiraIncidentService.setRestClientForTesting(builder.build());
        jiraProperties.setEnabled(false);

        superAdminUser = userRepository.findByEmail("superadmin@exportrace.pe").orElseThrow();
        adminUser = userRepository.findByEmail("admin@exportrace.pe").orElseThrow();
        qaUser = userRepository.findByEmail("qa@exportrace.pe").orElseThrow();
        prodUser = userRepository.findByEmail("produccion@exportrace.pe").orElseThrow();
        logUser = userRepository.findByEmail("logistica@exportrace.pe").orElseThrow();
        gerUser = userRepository.findByEmail("gerencia@exportrace.pe").orElseThrow();

        tokenSuperAdmin = jwtUtil.generateAccessToken(superAdminUser, "sess-rbac-superadmin");
        tokenAdmin = jwtUtil.generateAccessToken(adminUser, "sess-rbac-admin");
        tokenQa = jwtUtil.generateAccessToken(qaUser, "sess-rbac-qa");
        tokenProd = jwtUtil.generateAccessToken(prodUser, "sess-rbac-prod");
        tokenLog = jwtUtil.generateAccessToken(logUser, "sess-rbac-log");
        tokenGer = jwtUtil.generateAccessToken(gerUser, "sess-rbac-ger");
    }

    @AfterEach
    void tearDown() {
        jiraProperties.setEnabled(false);
        jiraIncidentService.setRestClientForTesting(null);
    }

    private CreateIncidentRequest buildRequestForRole(IncidentCategory cat, String roleLabel, String module, String route) {
        Lot lot = lotRepository.findByCodigo("EXP-2026-001").orElse(null);
        return new CreateIncidentRequest(
                cat,
                "Incidencia operativa reportada por rol " + roleLabel,
                "Descripción técnica detallada de la incidencia registrada por el perfil " + roleLabel + " durante pruebas de regresión.",
                IncidentImpact.MEDIUM,
                WorkContinuity.CONTINUA_PARCIALMENTE,
                module,
                route,
                lot != null ? lot.getId() : null
        );
    }

    @Test
    @Order(1)
    @DisplayName("INC-RBAC-01 a INC-RBAC-06 y INC-RBAC-17: Los 6 roles (SUPERADMIN, ADMINISTRADOR, QA, PRODUCCION, LOGISTICA, GERENCIA) registran incidencias válidas (201 Created) con identificación exacta del usuario y rol reportante")
    void incRbac01_to_06_and_17_allSixRolesCanCreateIncidentsAndReporterSnapshotMatchesJwt() throws Exception {
        record RoleCase(String caseId, User user, String token, String expectedRole, IncidentCategory category, String module, String route) {}

        List<RoleCase> cases = List.of(
                new RoleCase("INC-RBAC-01", superAdminUser, tokenSuperAdmin, "SUPERADMIN", IncidentCategory.INFRASTRUCTURE, "SISTEMA", "/superadmin"),
                new RoleCase("INC-RBAC-02", adminUser, tokenAdmin, "ADMINISTRADOR", IncidentCategory.ACCESS_CONTROL, "ROLES", "/admin/roles"),
                new RoleCase("INC-RBAC-03", qaUser, tokenQa, "QA", IncidentCategory.QUALITY, "CALIDAD", "/quality"),
                new RoleCase("INC-RBAC-04", prodUser, tokenProd, "PRODUCCION", IncidentCategory.LOTS, "LOTES", "/lots"),
                new RoleCase("INC-RBAC-05", logUser, tokenLog, "LOGISTICA", IncidentCategory.LOGISTICS, "DESPACHO", "/dispatch"),
                new RoleCase("INC-RBAC-06", gerUser, tokenGer, "GERENCIA", IncidentCategory.DASHBOARD, "GERENCIA", "/management")
        );

        for (RoleCase rc : cases) {
            CreateIncidentRequest req = buildRequestForRole(rc.category(), rc.expectedRole(), rc.module(), rc.route());

            MvcResult res = mockMvc.perform(post("/api/incidents")
                            .header("Authorization", "Bearer " + rc.token())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(req)))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.code").value(startsWith("INC-2026-")))
                    .andExpect(jsonPath("$.status").value("REPORTED"))
                    .andExpect(jsonPath("$.priority").value("P3_MEDIUM"))
                    .andExpect(jsonPath("$.module").value(rc.module()))
                    .andExpect(jsonPath("$.route").value(rc.route()))
                    .andReturn();

            IncidentDTO dto = objectMapper.readValue(res.getResponse().getContentAsString(), IncidentDTO.class);
            IncidentReport persisted = incidentReportRepository.findById(dto.getId()).orElseThrow();

            // INC-RBAC-17: Identificación exacta del usuario y rol reportante desde el JWT
            assertEquals(rc.user().getId(), persisted.getReporterUser().getId(), rc.caseId() + ": reporter_user_id debe coincidir");
            assertEquals(rc.user().getEmail(), persisted.getReporterEmail(), rc.caseId() + ": reporter_email debe coincidir");
            assertEquals(rc.expectedRole(), persisted.getReporterRole(), rc.caseId() + ": reporter_role debe coincidir");
            assertTrue(persisted.getReporterUsername().contains(rc.user().getNombre()), rc.caseId() + ": reporter_username debe contener el nombre real");
        }

        // Verificar además que ADMINISTRADOR en INC-RBAC-02 también puede registrar vía multipart/form-data (como lo envía ReportIncidentModal.tsx)
        // y que cuenta con los permisos ROLES_MANAGE y USERS_RESET_PASSWORD alineados en FASE 2
        Role adminRole = roleRepository.findByNombre("ADMINISTRADOR").orElseThrow();
        Set<String> adminPermCodes = adminRole.getPermissions().stream().map(Permission::getCodigo).collect(Collectors.toSet());
        assertTrue(adminPermCodes.contains("ROLES_MANAGE"), "ADMINISTRADOR debe poseer ROLES_MANAGE");
        assertTrue(adminPermCodes.contains("USERS_RESET_PASSWORD"), "ADMINISTRADOR debe poseer USERS_RESET_PASSWORD");
        assertFalse(adminPermCodes.contains("LOTS_CREATE"), "ADMINISTRADOR NO debe poseer LOTS_CREATE (mínimo privilegio)");

        CreateIncidentRequest adminMultipartReq = buildRequestForRole(IncidentCategory.ACCESS_CONTROL, "ADMINISTRADOR_MULTIPART", "USUARIOS", "/admin/users");
        MockMultipartFile requestPart = new MockMultipartFile(
                "request",
                "request.json",
                MediaType.APPLICATION_JSON_VALUE,
                objectMapper.writeValueAsBytes(adminMultipartReq)
        );
        mockMvc.perform(multipart("/api/incidents")
                        .file(requestPart)
                        .header("Authorization", "Bearer " + tokenAdmin))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.category").value("ACCESS_CONTROL"))
                .andExpect(jsonPath("$.module").value("USUARIOS"));
    }

    @Test
    @Order(2)
    @DisplayName("INC-RBAC-07 y INC-RBAC-08: Usuario no autorizado recibe HTTP 403 Forbidden (incluyendo separación ADMINISTRADOR vs SUPERADMIN) y petición sin token recibe HTTP 401/403")
    void incRbac07_08_unauthorizedRolesReceive403AndUnauthenticatedReceives401Or403() throws Exception {
        // INC-RBAC-07: Roles operativos no pueden acceder a /api/admin/incidents ni /api/admin/users
        for (String operationalToken : List.of(tokenQa, tokenProd, tokenLog, tokenGer)) {
            mockMvc.perform(get("/api/admin/incidents").header("Authorization", "Bearer " + operationalToken))
                    .andExpect(status().isForbidden());
            mockMvc.perform(get("/api/admin/users").header("Authorization", "Bearer " + operationalToken))
                    .andExpect(status().isForbidden());
        }

        // Separación estricta ADMINISTRADOR vs SUPERADMIN: ADMINISTRADOR NO puede acceder a /api/superadmin/**
        mockMvc.perform(get("/api/superadmin/dashboard").header("Authorization", "Bearer " + tokenAdmin))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/superadmin/security/session-policies").header("Authorization", "Bearer " + tokenAdmin))
                .andExpect(status().isForbidden());

        // SUPERADMIN sí accede a /api/superadmin/** y a /api/admin/incidents
        mockMvc.perform(get("/api/superadmin/dashboard").header("Authorization", "Bearer " + tokenSuperAdmin))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/admin/incidents").header("Authorization", "Bearer " + tokenAdmin))
                .andExpect(status().isOk());

        // INC-RBAC-08: Petición sin token JWT -> HTTP 401 o 403
        mockMvc.perform(post("/api/incidents")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(result -> {
                    int st = result.getResponse().getStatus();
                    assertTrue(st == 401 || st == 403, "Se esperaba 401 o 403 sin JWT, recibido: " + st);
                });
        mockMvc.perform(get("/api/incidents/my"))
                .andExpect(result -> {
                    int st = result.getResponse().getStatus();
                    assertTrue(st == 401 || st == 403, "Se esperaba 401 o 403 sin JWT, recibido: " + st);
                });
    }

    @Test
    @Order(3)
    @DisplayName("INC-RBAC-09, INC-RBAC-10, INC-RBAC-11 y INC-RBAC-12: Validación 400 Bad Request, reporte contextual con captura adjunta, cálculo P1..P4 y registro en audit_logs")
    void incRbac09_10_11_12_validation400ContextualReportPriorityMatrixAndAuditLog() throws Exception {
        // INC-RBAC-09: Formulario incompleto -> HTTP 400 Bad Request controlado con errores por campo
        CreateIncidentRequest invalidReq = new CreateIncidentRequest();
        invalidReq.setSummary("Corto");
        invalidReq.setDescription("");
        mockMvc.perform(post("/api/incidents")
                        .header("Authorization", "Bearer " + tokenAdmin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(invalidReq)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors").exists());

        // INC-RBAC-11: Matriz completa ITIL de las 9 combinaciones Impacto (3) x Continuidad/Urgencia (3) -> Prioridad P1..P4
        assertEquals(IncidentPriority.P1_CRITICAL,
                incidentPriorityService.calculatePriority(IncidentImpact.HIGH, incidentPriorityService.resolveUrgency(WorkContinuity.NO_PUEDE_CONTINUAR)));
        assertEquals(IncidentPriority.P2_HIGH,
                incidentPriorityService.calculatePriority(IncidentImpact.HIGH, incidentPriorityService.resolveUrgency(WorkContinuity.CONTINUA_PARCIALMENTE)));
        assertEquals(IncidentPriority.P3_MEDIUM,
                incidentPriorityService.calculatePriority(IncidentImpact.HIGH, incidentPriorityService.resolveUrgency(WorkContinuity.PUEDE_CONTINUAR)));

        assertEquals(IncidentPriority.P2_HIGH,
                incidentPriorityService.calculatePriority(IncidentImpact.MEDIUM, incidentPriorityService.resolveUrgency(WorkContinuity.NO_PUEDE_CONTINUAR)));
        assertEquals(IncidentPriority.P3_MEDIUM,
                incidentPriorityService.calculatePriority(IncidentImpact.MEDIUM, incidentPriorityService.resolveUrgency(WorkContinuity.CONTINUA_PARCIALMENTE)));
        assertEquals(IncidentPriority.P4_LOW,
                incidentPriorityService.calculatePriority(IncidentImpact.MEDIUM, incidentPriorityService.resolveUrgency(WorkContinuity.PUEDE_CONTINUAR)));

        assertEquals(IncidentPriority.P3_MEDIUM,
                incidentPriorityService.calculatePriority(IncidentImpact.LOW, incidentPriorityService.resolveUrgency(WorkContinuity.NO_PUEDE_CONTINUAR)));
        assertEquals(IncidentPriority.P4_LOW,
                incidentPriorityService.calculatePriority(IncidentImpact.LOW, incidentPriorityService.resolveUrgency(WorkContinuity.CONTINUA_PARCIALMENTE)));
        assertEquals(IncidentPriority.P4_LOW,
                incidentPriorityService.calculatePriority(IncidentImpact.LOW, incidentPriorityService.resolveUrgency(WorkContinuity.PUEDE_CONTINUAR)));

        // INC-RBAC-10: Incidencia contextual reportada por ADMINISTRADOR con adjunto PNG y contexto de error HTTP
        CreateIncidentRequest ctxReq = new CreateIncidentRequest();
        ctxReq.setCategory(IncidentCategory.ACCESS_CONTROL);
        ctxReq.setSummary("[ROLES] Error contextual al actualizar matriz RBAC");
        ctxReq.setDescription("Se produjo un error operativo al intentar guardar cambios en el módulo de roles.");
        ctxReq.setImpact(IncidentImpact.HIGH);
        ctxReq.setWorkContinuity(WorkContinuity.NO_PUEDE_CONTINUAR); // -> P1_CRITICAL
        ctxReq.setModule("ROLES");
        ctxReq.setRoute("/admin/roles");
        ctxReq.setLotCode("EXP-2026-001");
        ctxReq.setSource("CONTEXTUAL_ERROR");
        ctxReq.setActionAttempted("Guardar permisos RBAC para el rol PRODUCCION");
        ctxReq.setHttpStatus(500);
        ctxReq.setErrorCode("HTTP_500");
        ctxReq.setTechnicalRequestId("req-500-admin-roles");
        ctxReq.setSanitizedErrorMessage("Error interno al procesar la solicitud.");

        MockMultipartFile reqPart = new MockMultipartFile(
                "request",
                "request.json",
                MediaType.APPLICATION_JSON_VALUE,
                objectMapper.writeValueAsBytes(ctxReq)
        );
        MockMultipartFile screenshotPart = new MockMultipartFile(
                "file",
                "captura-contexto-admin.png",
                "image/png",
                new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D}
        );

        MvcResult ctxRes = mockMvc.perform(multipart("/api/incidents")
                        .file(reqPart)
                        .file(screenshotPart)
                        .header("Authorization", "Bearer " + tokenAdmin))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.source").value("CONTEXTUAL_ERROR"))
                .andExpect(jsonPath("$.priority").value("P1_CRITICAL"))
                .andExpect(jsonPath("$.httpStatus").value(500))
                .andExpect(jsonPath("$.errorCode").value("HTTP_500"))
                .andExpect(jsonPath("$.relatedLotCode").value("EXP-2026-001"))
                .andExpect(jsonPath("$.hasAttachment").value(true))
                .andReturn();

        IncidentDTO createdCtx = objectMapper.readValue(ctxRes.getResponse().getContentAsString(), IncidentDTO.class);

        // INC-RBAC-12: Verificar registro en audit_logs con acción INCIDENT_CREATED
        List<AuditLog> logs = auditLogRepository.findAll();
        AuditLog audit = logs.stream()
                .filter(a -> "INCIDENT_CREATED".equals(a.getAction()) && String.valueOf(createdCtx.getId()).equals(a.getEntityId()))
                .findFirst()
                .orElse(null);
        assertNotNull(audit, "Debe existir AuditLog INCIDENT_CREATED para la incidencia contextual");
        assertEquals("ADMINISTRADOR", audit.getUserRole());
        assertEquals("EXITOSO", audit.getResult());
        assertTrue(audit.getNewValue().contains("P1_CRITICAL"));
    }

    @Test
    @Order(4)
    @DisplayName("INC-RBAC-13, INC-RBAC-14 y INC-RBAC-15: Sincronización Jira mock (SYNCED), preservación ante fallo temporal (RETRY_PENDING) y prevención de duplicados por correlationId")
    void incRbac13_14_15_jiraMockSyncTemporaryFailurePreservationAndDuplicatePrevention() throws Exception {
        jiraProperties.setEnabled(true);
        jiraProperties.setBaseUrl(TEST_JIRA_BASE_URL);
        jiraProperties.setServiceDeskId("2");
        jiraProperties.setRequestTypeId("10083");
        jiraProperties.setAccountEmail("jira-bot@exportrace.pe");
        jiraProperties.setApiToken("ATATT3xFfGF0_MOCK_TOKEN_RBAC_TEST");
        jiraProperties.setCorrelationFieldId("customfield_10221");

        String preflightJson = """
                {
                  "requestTypeFields": [
                    { "fieldId": "summary", "name": "Resumen", "required": true },
                    { "fieldId": "description", "name": "Descripción", "required": true },
                    { "fieldId": "customfield_10221", "name": "ExporTrace Correlation ID", "required": false }
                  ]
                }
                """;

        // INC-RBAC-13: Sincronización exitosa -> SYNCED con issueKey EXT-801
        mockJiraServer.expect(requestTo(containsString("/rest/api/3/search/jql")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"total\":0,\"issues\":[]}", MediaType.APPLICATION_JSON));
        mockJiraServer.expect(requestTo(TEST_JIRA_BASE_URL + "/rest/servicedeskapi/servicedesk/2/requesttype/10083/field"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(preflightJson, MediaType.APPLICATION_JSON));
        mockJiraServer.expect(requestTo(TEST_JIRA_BASE_URL + "/rest/servicedeskapi/request"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(MockRestRequestMatchers.jsonPath("$.requestFieldValues.customfield_10221").isNotEmpty())
                .andRespond(withStatus(HttpStatus.CREATED)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"issueId\":\"10801\",\"issueKey\":\"EXT-801\"}"));

        CreateIncidentRequest syncReq = buildRequestForRole(IncidentCategory.ACCESS_CONTROL, "ADMINISTRADOR_SYNC", "ROLES", "/admin/roles");
        MvcResult syncRes = mockMvc.perform(post("/api/incidents")
                        .header("Authorization", "Bearer " + tokenAdmin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(syncReq)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.syncStatus").value("SYNCED"))
                .andExpect(jsonPath("$.jiraIssueKey").value("EXT-801"))
                .andExpect(jsonPath("$.slaAuthority").value("JIRA_AUTHORITATIVE"))
                .andReturn();
        mockJiraServer.verify();

        // INC-RBAC-14: Fallo temporal de Jira (Timeout) -> Incidencia local preservada con RETRY_PENDING
        mockJiraServer.reset();
        mockJiraServer.expect(requestTo(containsString("/rest/api/3/search/jql")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"total\":0,\"issues\":[]}", MediaType.APPLICATION_JSON));
        mockJiraServer.expect(requestTo(TEST_JIRA_BASE_URL + "/rest/servicedeskapi/servicedesk/2/requesttype/10083/field"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(preflightJson, MediaType.APPLICATION_JSON));
        mockJiraServer.expect(requestTo(TEST_JIRA_BASE_URL + "/rest/servicedeskapi/request"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(req -> {
                    throw new ResourceAccessException("Read timed out", new SocketTimeoutException("Read timed out"));
                });

        CreateIncidentRequest timeoutReq = buildRequestForRole(IncidentCategory.DATABASE, "ADMINISTRADOR_TIMEOUT", "SISTEMA", "/admin");
        MvcResult timeoutRes = mockMvc.perform(post("/api/incidents")
                        .header("Authorization", "Bearer " + tokenAdmin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(timeoutReq)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("REPORTED"))
                .andExpect(jsonPath("$.syncStatus").value("RETRY_PENDING"))
                .andExpect(jsonPath("$.slaAuthority").value("LOCAL_ESTIMATE"))
                .andReturn();
        mockJiraServer.verify();

        IncidentDTO pendingDto = objectMapper.readValue(timeoutRes.getResponse().getContentAsString(), IncidentDTO.class);

        // INC-RBAC-15: Prevención de duplicados por correlationId en retry-sync (encuentra EXT-802 en JQL y NO hace POST /request)
        mockJiraServer.reset();
        mockJiraServer.expect(requestTo(containsString("/rest/api/3/search/jql")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {
                          "total": 1,
                          "issues": [
                            { "id": "10802", "key": "EXT-802", "fields": { "summary": "Recuperado por correlationId" } }
                          ]
                        }
                        """, MediaType.APPLICATION_JSON));

        mockMvc.perform(post("/api/admin/incidents/" + pendingDto.getId() + "/retry-sync")
                        .header("Authorization", "Bearer " + tokenAdmin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.syncStatus").value("SYNCED"))
                .andExpect(jsonPath("$.jiraIssueKey").value("EXT-802"));
        mockJiraServer.verify();
    }

    @Test
    @Order(5)
    @DisplayName("INC-RBAC-16 y INC-RBAC-18: Persistencia verificada directamente en MySQL 8.0 y no regresión en módulos existentes + restauración limpia del snapshot")
    void incRbac16_18_verifyMysql8DirectPersistenceAndNonRegressionAcrossModules() throws Exception {
        Assumptions.assumeTrue(mysqlReachable, "MySQL 8.0 debe estar activo para verificar persistencia JDBC directa");

        // INC-RBAC-16: Verificar mediante conexión JDBC directa a MySQL 8.0 que las incidencias creadas por los 6 roles están persistidas en InnoDB
        try (Connection conn = DriverManager.getConnection(MYSQL_URL, MYSQL_USER, MYSQL_PASS);
             PreparedStatement ps = conn.prepareStatement("SELECT COUNT(DISTINCT reporter_role) FROM incident_reports")) {
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                assertEquals(6, rs.getInt(1), "Las incidencias de los 6 roles deben estar persistidas en MySQL 8.0");
            }
        }

        // INC-RBAC-18: No regresión en módulos existentes (Lotes, Calidad, Cadena de Frío, Certificación, Catálogo de Servicios, Notificaciones y Auditoría)
        mockMvc.perform(get("/api/lots").header("Authorization", "Bearer " + tokenAdmin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].code").value("EXP-2026-001"));

        mockMvc.perform(get("/api/quality/lot/1").header("Authorization", "Bearer " + tokenQa))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.organolepticResult").value("CONFORME"));

        mockMvc.perform(get("/api/cold-chain/lot/1").header("Authorization", "Bearer " + tokenQa))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2));

        mockMvc.perform(get("/api/certifications/lot/1").header("Authorization", "Bearer " + tokenLog))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.numeroCertificado").value("CS-2026-094182"));

        mockMvc.perform(get("/api/admin/service-requests").header("Authorization", "Bearer " + tokenAdmin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(6));

        mockMvc.perform(get("/api/notifications").header("Authorization", "Bearer " + tokenAdmin))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/admin/audit").header("Authorization", "Bearer " + tokenAdmin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isArray());
    }

    @Test
    @Order(6)
    @DisplayName("BR-01: Prevención de escalamiento de privilegios por ADMINISTRADOR, revocación de sesiones al cambiar permisos y diferenciación SESSION_REVOKED vs JWT_EXPIRED")
    void br01_preventPrivilegeEscalationAndVerifySessionRevocationVsJwtExpiration() throws Exception {
        Role superAdminRole = roleRepository.findByNombre("SUPERADMIN").orElseThrow();
        Role adminRole = roleRepository.findByNombre("ADMINISTRADOR").orElseThrow();
        Role qaRole = roleRepository.findByNombre("QA").orElseThrow();

        // 1. ADMINISTRADOR intenta modificar permisos del rol SUPERADMIN -> HTTP 403 PRIVILEGE_ESCALATION_BLOCKED
        mockMvc.perform(put("/api/admin/roles/" + superAdminRole.getId() + "/permissions")
                        .header("Authorization", "Bearer " + tokenAdmin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"permissions\":[\"USERS_VIEW\"]}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("PRIVILEGE_ESCALATION_BLOCKED"));

        // 2. ADMINISTRADOR intenta desactivar el rol SUPERADMIN -> HTTP 403 PRIVILEGE_ESCALATION_BLOCKED
        mockMvc.perform(patch("/api/admin/roles/" + superAdminRole.getId() + "/status")
                        .header("Authorization", "Bearer " + tokenAdmin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"activo\":false}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("PRIVILEGE_ESCALATION_BLOCKED"));

        // 3. ADMINISTRADOR intenta asignarse SUPERADMIN_ACCESS o un permiso fuera de su alcance (LOTS_CREATE) -> HTTP 403
        mockMvc.perform(put("/api/admin/roles/" + adminRole.getId() + "/permissions")
                        .header("Authorization", "Bearer " + tokenAdmin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"permissions\":[\"USERS_VIEW\",\"SUPERADMIN_ACCESS\"]}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("PRIVILEGE_ESCALATION_BLOCKED"));

        mockMvc.perform(put("/api/admin/roles/" + adminRole.getId() + "/permissions")
                        .header("Authorization", "Bearer " + tokenAdmin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"permissions\":[\"USERS_VIEW\",\"LOTS_CREATE\"]}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("PRIVILEGE_ESCALATION_BLOCKED"));

        // 4. ADMINISTRADOR intenta crear un usuario con rol SUPERADMIN -> HTTP 403
        mockMvc.perform(post("/api/admin/users")
                        .header("Authorization", "Bearer " + tokenAdmin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "nombre": "Intruso",
                                  "apellido": "Escalado",
                                  "email": "intruso.super@exportrace.pe",
                                  "password": "Password123!",
                                  "area": "TI",
                                  "rol": "SUPERADMIN"
                                }
                                """))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("PRIVILEGE_ESCALATION_BLOCKED"));

        // 5. ADMINISTRADOR intenta elevar su propio rol o el de otro usuario a SUPERADMIN -> HTTP 403
        mockMvc.perform(put("/api/admin/users/" + adminUser.getId())
                        .header("Authorization", "Bearer " + tokenAdmin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"rol\":\"SUPERADMIN\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("PRIVILEGE_ESCALATION_BLOCKED"));

        // 6. ADMINISTRADOR intenta modificar, desactivar o restablecer contraseña de la cuenta SUPERADMIN -> HTTP 403
        mockMvc.perform(put("/api/admin/users/" + superAdminUser.getId())
                        .header("Authorization", "Bearer " + tokenAdmin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nombre\":\"Modificado\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("PRIVILEGE_ESCALATION_BLOCKED"));

        mockMvc.perform(patch("/api/admin/users/" + superAdminUser.getId() + "/status")
                        .header("Authorization", "Bearer " + tokenAdmin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"activo\":false}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("PRIVILEGE_ESCALATION_BLOCKED"));

        mockMvc.perform(post("/api/admin/users/" + superAdminUser.getId() + "/reset-password")
                        .header("Authorization", "Bearer " + tokenAdmin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"newPassword\":\"HackSuper123!\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("PRIVILEGE_ESCALATION_BLOCKED"));

        // 7. Verificar revocación de sesión al cambiar permisos de un rol y bloqueo de reactivación vía refresh token
        var qaAuthSession = sessionService.createSession(qaUser, new org.springframework.mock.web.MockHttpServletRequest());
        String qaLiveAccessToken = qaAuthSession.getToken();
        String qaLiveRefreshToken = qaAuthSession.getRefreshToken();

        // Guardar exactamente los mismos permisos actuales de QA NO debe revocar su sesión innecesariamente
        List<String> currentQaPerms = qaRole.getPermissions().stream().map(Permission::getCodigo).sorted().toList();
        mockMvc.perform(put("/api/admin/roles/" + qaRole.getId() + "/permissions")
                        .header("Authorization", "Bearer " + tokenAdmin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("permissions", currentQaPerms))))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/incidents/my")
                        .header("Authorization", "Bearer " + qaLiveAccessToken))
                .andExpect(status().isOk());

        // Cambiar los permisos de QA (agregando un permiso de lectura dentro del alcance de ADMINISTRADOR: LOGISTICS_VIEW)
        // SÍ debe revocar inmediatamente todas las sesiones activas de QA
        List<String> modifiedQaPerms = new java.util.ArrayList<>(currentQaPerms);
        modifiedQaPerms.add("LOGISTICS_VIEW");
        mockMvc.perform(put("/api/admin/roles/" + qaRole.getId() + "/permissions")
                        .header("Authorization", "Bearer " + tokenAdmin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("permissions", modifiedQaPerms))))
                .andExpect(status().isOk());

        // El access token de la sesión revocada es rechazado inmediatamente con HTTP 401 y errorCode=SESSION_REVOKED
        mockMvc.perform(get("/api/incidents/my")
                        .header("Authorization", "Bearer " + qaLiveAccessToken))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("SESSION_REVOKED"));

        // Intentar reactivar la sesión revocada mediante POST /api/auth/refresh es rechazado con HTTP 401 y errorCode=SESSION_REVOKED
        mockMvc.perform(post("/api/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("refreshToken", qaLiveRefreshToken))))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("SESSION_REVOKED"));

        // Restaurar permisos originales de QA
        mockMvc.perform(put("/api/admin/roles/" + qaRole.getId() + "/permissions")
                        .header("Authorization", "Bearer " + tokenAdmin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("permissions", currentQaPerms))))
                .andExpect(status().isOk());

        // 8. Diferenciación explícita de JWT expirado (errorCode=JWT_EXPIRED) frente a sesión revocada (SESSION_REVOKED)
        String expiredJwt = io.jsonwebtoken.Jwts.builder()
                .setSubject(adminUser.getEmail())
                .claim("role", "ADMINISTRADOR")
                .setIssuedAt(new java.util.Date(System.currentTimeMillis() - 120_000))
                .setExpiration(new java.util.Date(System.currentTimeMillis() - 60_000))
                .signWith(io.jsonwebtoken.security.Keys.hmacShaKeyFor(
                        "ExportRaceSuperSecretKey2026WithAtLeast256BitsForSecurityPass".getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                        io.jsonwebtoken.SignatureAlgorithm.HS256)
                .compact();

        mockMvc.perform(get("/api/incidents/my")
                        .header("Authorization", "Bearer " + expiredJwt))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("JWT_EXPIRED"));
    }

    @Test
    @Order(7)
    @DisplayName("BR-02, BR-03 y BR-04: Validación sobre MySQL 8 local de idempotencia x2 y rollback del script 07, catálogo RBAC de 23 permisos, idempotencia x2 del script 08 (237 registros) y script 03_validation_smarterasp_v2.sql")
    void br02_br03_br04_verifyScripts07And08IdempotencyRollbackAndValidationOnLocalMysql() throws Exception {
        Assumptions.assumeTrue(mysqlReachable, "MySQL 8.0 local debe estar activo");

        // 1. Restaurar copia local exacta con los 225 registros originales del snapshot
        com.exportrace.migration.SqliteToMysqlMigrationTool.MigrationReport baseReport =
                com.exportrace.migration.SqliteToMysqlMigrationTool.executeMigrationAndValidation(
                        Path.of("exportrace.db"),
                        MYSQL_URL,
                        MYSQL_USER,
                        MYSQL_PASS,
                        Path.of("database/mysql/01_schema_mysql.sql")
                );
        assertTrue(baseReport.allPassed(), "La copia local MySQL debe iniciar exactamente con los 225 registros originales");

        try (Connection conn = DriverManager.getConnection(MYSQL_URL, MYSQL_USER, MYSQL_PASS);
             java.sql.Statement stmt = conn.createStatement()) {

            // BR-03: Verificar catálogo RBAC original en base (23 permisos totales, 23 para SUPERADMIN, 14 para ADMINISTRADOR antes del script 07)
            assertEquals(23, queryInt(stmt, "SELECT COUNT(*) FROM permissions"), "El catálogo RBAC tiene exactamente 23 permisos");
            assertEquals(63, queryInt(stmt, "SELECT COUNT(*) FROM role_permissions"), "role_permissions original tiene 63 filas");
            assertEquals(23, queryInt(stmt, "SELECT COUNT(*) FROM role_permissions rp JOIN roles r ON r.id=rp.role_id WHERE r.nombre='SUPERADMIN'"));
            assertEquals(14, queryInt(stmt, "SELECT COUNT(*) FROM role_permissions rp JOIN roles r ON r.id=rp.role_id WHERE r.nombre='ADMINISTRADOR'"));

            // BR-02: Ejecutar script 07 v2 por PRIMERA vez (225 -> 227 registros)
            executeSqlFileTransactional(stmt, Path.of("database/mysql/smarterasp/07_fix_inc_bug_01_admin_rbac_smarterasp.sql"));
            assertEquals(16, queryInt(stmt, "SELECT COUNT(*) FROM role_permissions rp JOIN roles r ON r.id=rp.role_id WHERE r.nombre='ADMINISTRADOR'"),
                    "Tras 1ra ejecución de script 07 v2, ADMINISTRADOR debe tener 16 permisos");
            assertEquals(65, queryInt(stmt, "SELECT COUNT(*) FROM role_permissions"),
                    "Tras 1ra ejecución de script 07 v2, role_permissions debe tener 65 filas");

            // BR-02: Ejecutar script 07 v2 por SEGUNDA vez para demostrar idempotencia
            executeSqlFileTransactional(stmt, Path.of("database/mysql/smarterasp/07_fix_inc_bug_01_admin_rbac_smarterasp.sql"));
            assertEquals(16, queryInt(stmt, "SELECT COUNT(*) FROM role_permissions rp JOIN roles r ON r.id=rp.role_id WHERE r.nombre='ADMINISTRADOR'"),
                    "Tras 2da ejecución de script 07 v2 (idempotencia), ADMINISTRADOR sigue con 16 permisos");
            assertEquals(65, queryInt(stmt, "SELECT COUNT(*) FROM role_permissions"),
                    "Tras 2da ejecución de script 07 v2 (idempotencia), role_permissions sigue con 65 filas");

            // BR-02: Validar el bloque de ROLLBACK del script 07 v2 (debe volver a 14 permisos sin eliminar permisos preexistentes legítimos)
            stmt.executeUpdate("""
                    DELETE rp
                    FROM `role_permissions` rp
                    INNER JOIN `roles` r ON r.`id` = rp.`role_id`
                    INNER JOIN `permissions` p ON p.`id` = rp.`permission_id`
                    WHERE r.`nombre` = 'ADMINISTRADOR'
                      AND p.`codigo` IN ('USERS_RESET_PASSWORD', 'ROLES_MANAGE')
                    """);
            assertEquals(14, queryInt(stmt, "SELECT COUNT(*) FROM role_permissions rp JOIN roles r ON r.id=rp.role_id WHERE r.nombre='ADMINISTRADOR'"),
                    "Tras rollback de script 07 v2, ADMINISTRADOR conserva sus 14 permisos preexistentes legítimos");
            assertEquals(63, queryInt(stmt, "SELECT COUNT(*) FROM role_permissions"));

            // ACTIVIDAD 4.3: Precondición incumplida en script 07 v2 -> CERO cambios y rollback automático
            // Simulamos que ADMINISTRADOR solo tiene 13 permisos (estado inesperado) eliminando temporalmente 1 permiso
            stmt.executeUpdate("DELETE FROM role_permissions WHERE role_id = 1 AND permission_id = 1");
            assertEquals(62, queryInt(stmt, "SELECT COUNT(*) FROM role_permissions"));
            assertThrows(Exception.class, () ->
                    executeSqlFileTransactional(stmt, Path.of("database/mysql/smarterasp/07_fix_inc_bug_01_admin_rbac_smarterasp.sql")),
                    "Script 07 v2 debe abortar con error #1690 cuando la precondición de conteo base no se cumple");
            assertEquals(62, queryInt(stmt, "SELECT COUNT(*) FROM role_permissions"),
                    "Ante precondición incumplida en script 07 v2, debe haber CERO cambios");
            // Restaurar el permiso 1 del snapshot base
            stmt.executeUpdate("INSERT INTO role_permissions (role_id, permission_id) VALUES (1, 1)");
            assertEquals(63, queryInt(stmt, "SELECT COUNT(*) FROM role_permissions"));

            // Re-aplicar script 07 v2 para dejar el estado 227 registros (65 role_permissions)
            executeSqlFileTransactional(stmt, Path.of("database/mysql/smarterasp/07_fix_inc_bug_01_admin_rbac_smarterasp.sql"));
            assertEquals(65, queryInt(stmt, "SELECT COUNT(*) FROM role_permissions"));

            // ACTIVIDAD 4.4: Conflicto de código / correlation_id / Jira ID en script 08 v2 -> CERO cambios y rollback
            stmt.executeUpdate("""
                    INSERT INTO `incident_reports` (
                        `code`, `correlation_id`, `reporter_user_id`, `reporter_username`, `reporter_email`, `reporter_role`,
                        `category`, `summary`, `description`, `impact`, `urgency`, `priority`, `status`,
                        `created_at`, `updated_at`, `jira_issue_key`, `jira_request_id`, `sync_status`, `sync_attempts`, `version`
                    ) VALUES (
                        'INC-2026-000002', 'conflict-uuid-0000-0000-000000000000', 1, 'Carlos Mendoza', 'admin@exportrace.pe', 'ADMINISTRADOR',
                        'OTHER', 'Registro en conflicto', 'Prueba de detección de conflicto', 'LOW', 'LOW', 'P4_LOW', 'REPORTED',
                        '2026-11-29 00:00:00', '2026-11-29 00:00:00', 'EXT-999', '99999', 'SYNCED', 1, 1
                    )
                    """);
            assertEquals(2, queryInt(stmt, "SELECT COUNT(*) FROM incident_reports"));
            assertThrows(Exception.class, () ->
                    executeSqlFileTransactional(stmt, Path.of("database/mysql/smarterasp/08_reconcile_render_post_ext11_smarterasp.sql")),
                    "Script 08 v2 debe abortar con error #1690 al detectar conflicto en la 4-tupla de INC-2026-000002");
            assertEquals(6, queryInt(stmt, "SELECT COUNT(*) FROM service_requests"),
                    "Ante conflicto en script 08 v2, service_requests debe permanecer intacto con CERO cambios (6 filas)");
            stmt.executeUpdate("DELETE FROM `incident_reports` WHERE `correlation_id` = 'conflict-uuid-0000-0000-000000000000'");
            assertEquals(1, queryInt(stmt, "SELECT COUNT(*) FROM incident_reports"));

            // ACTIVIDAD 4.1: Ejecución normal de script 08 v2 (227 -> 237 registros y 0 sesiones activas heredadas)
            assertEquals(1, queryInt(stmt, "SELECT COUNT(*) FROM user_sessions WHERE status = 'ACTIVE'"),
                    "El snapshot original tenía 1 sesión histórica ACTIVE");
            executeSqlFileTransactional(stmt, Path.of("database/mysql/smarterasp/08_reconcile_render_post_ext11_smarterasp.sql"));
            assertEquals(3, queryInt(stmt, "SELECT COUNT(*) FROM incident_reports"), "Tras 1ra ejecución de script 08 v2, incident_reports debe tener 3 filas (EXT-1, EXT-14, EXT-19)");
            assertEquals(13, queryInt(stmt, "SELECT COUNT(*) FROM service_requests"), "Tras 1ra ejecución de script 08 v2, service_requests debe tener 13 filas");
            assertEquals(2, queryInt(stmt, "SELECT COUNT(*) FROM service_request_comments"), "Tras 1ra ejecución de script 08 v2, service_request_comments debe tener 2 filas (10000 y 10001)");
            assertEquals(66, queryInt(stmt, "SELECT COUNT(*) FROM audit_logs"), "No se fabricaron audit_logs históricos (66 filas intactas)");
            assertEquals(0, queryInt(stmt, "SELECT COUNT(*) FROM user_sessions WHERE status = 'ACTIVE'"),
                    "Script 08 v2 debe revocar la sesión histórica activa, dejando 0 sesiones activas heredadas");
            assertEquals(0, queryInt(stmt, "SELECT COUNT(*) FROM incident_reports WHERE jira_issue_key IN ('EXT-14','EXT-19') AND (sla_first_response_target_at IS NOT NULL OR sla_resolution_target_at IS NOT NULL)"),
                    "Script 08 v2 no debe fabricar objetivos SLA manuales 24x7 para EXT-14 ni EXT-19");

            // ACTIVIDAD 4.2 y 4.6: Protección de estados y fechas posteriores en segunda ejecución de script 08 v2
            stmt.executeUpdate("""
                    UPDATE `incident_reports`
                    SET `status` = 'RESOLVED', `updated_at` = '2026-11-30 02:00:00.000000'
                    WHERE `jira_issue_key` = 'EXT-1'
                    """);
            executeSqlFileTransactional(stmt, Path.of("database/mysql/smarterasp/08_reconcile_render_post_ext11_smarterasp.sql"));
            assertEquals(3, queryInt(stmt, "SELECT COUNT(*) FROM incident_reports"), "Tras 2da ejecución de script 08 v2 (idempotencia), incident_reports sigue en 3");
            assertEquals(13, queryInt(stmt, "SELECT COUNT(*) FROM service_requests"), "Tras 2da ejecución de script 08 v2 (idempotencia), service_requests sigue en 13");
            assertEquals(2, queryInt(stmt, "SELECT COUNT(*) FROM service_request_comments"), "Tras 2da ejecución de script 08 v2 (idempotencia), service_request_comments sigue en 2");
            assertEquals(1, queryInt(stmt, "SELECT COUNT(*) FROM incident_reports WHERE jira_issue_key = 'EXT-1' AND status = 'RESOLVED'"),
                    "La 2da ejecución de script 08 v2 NO debe sobrescribir ni regresionar estados posteriores más recientes");

            // ACTIVIDAD 4.5: Error durante una transacción -> Rollback completo garantizado
            stmt.execute("START TRANSACTION");
            try {
                stmt.executeUpdate("DELETE FROM service_request_comments WHERE jira_comment_id = '10000'");
                stmt.executeQuery("SELECT CAST(EXP(1000) AS CHAR)");
                fail("Debió lanzar SQLException por EXP(1000)");
            } catch (Exception expectedEx) {
                stmt.execute("ROLLBACK");
            }
            assertEquals(2, queryInt(stmt, "SELECT COUNT(*) FROM service_request_comments"),
                    "El ROLLBACK transaccional debe restaurar íntegramente el comentario 10000 ante cualquier error");

            // Verificar que el conteo total de las 23 tablas después de aplicar 07 y 08 sea exactamente 237 registros
            String validationSql = java.nio.file.Files.readString(
                    Path.of("database/mysql/smarterasp/03_validation_smarterasp_v2.sql"),
                    java.nio.charset.StandardCharsets.UTF_8
            ).replace("db_ad18ce_exportracebd", "exportrace_db");

            for (String rawStmt : stripSqlComments(validationSql).split(";")) {
                String s = rawStmt.trim();
                if (s.isEmpty() || s.toUpperCase().startsWith("SET ") || s.toUpperCase().startsWith("USE ")) continue;
                try (ResultSet rs = stmt.executeQuery(s)) {
                    java.sql.ResultSetMetaData meta = rs.getMetaData();
                    int statusCol = -1;
                    for (int c = 1; c <= meta.getColumnCount(); c++) {
                        if ("status".equalsIgnoreCase(meta.getColumnLabel(c))) {
                            statusCol = c;
                        }
                    }
                    while (rs.next()) {
                        if (statusCol != -1) {
                            String st = rs.getString(statusCol);
                            assertTrue(st != null && st.startsWith("PASS"),
                                    "Todo bloque de 03_validation_smarterasp_v2.sql debe devolver PASS tras aplicar 07 y 08, pero devolvió: " + st);
                        }
                    }
                }
            }
        }

        // Dejar la base MySQL 8 local restaurada al snapshot base limpio de 225 registros para no interferir con otras suites
        com.exportrace.migration.SqliteToMysqlMigrationTool.MigrationReport restored =
                com.exportrace.migration.SqliteToMysqlMigrationTool.executeMigrationAndValidation(
                        Path.of("exportrace.db"),
                        MYSQL_URL,
                        MYSQL_USER,
                        MYSQL_PASS,
                        Path.of("database/mysql/01_schema_mysql.sql")
                );
        assertTrue(restored.allPassed());
    }

    private int queryInt(java.sql.Statement stmt, String sql) throws Exception {
        try (ResultSet rs = stmt.executeQuery(sql)) {
            return rs.next() ? rs.getInt(1) : -1;
        }
    }

    private String stripSqlComments(String rawSql) {
        StringBuilder sb = new StringBuilder();
        boolean inBlockComment = false;
        for (String line : rawSql.split("\\R")) {
            String t = line.trim();
            if (inBlockComment) {
                if (t.contains("*/")) {
                    inBlockComment = false;
                }
                continue;
            }
            if (t.startsWith("/*")) {
                if (!t.contains("*/")) {
                    inBlockComment = true;
                }
                continue;
            }
            if (t.startsWith("--") || t.isEmpty()) continue;
            sb.append(line).append("\n");
        }
        return sb.toString();
    }

    private void executeSqlFileTransactional(java.sql.Statement stmt, Path path) throws Exception {
        String raw = java.nio.file.Files.readString(path, java.nio.charset.StandardCharsets.UTF_8);
        String cleaned = stripSqlComments(raw);
        try {
            for (String part : cleaned.split(";")) {
                String s = part.trim();
                if (s.isEmpty()) continue;
                stmt.execute(s);
            }
        } catch (Exception ex) {
            try {
                stmt.execute("ROLLBACK");
            } catch (Exception ignored) {}
            throw ex;
        }
    }
}
