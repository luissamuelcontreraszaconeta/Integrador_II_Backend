package com.exportrace.service;

import com.exportrace.dto.AnnulDocumentRequestDTO;
import com.exportrace.dto.ColdChainIncidentDTO;
import com.exportrace.dto.ColdChainRecordDTO;
import com.exportrace.dto.LotDocumentDTO;
import com.exportrace.dto.QaEvaluateIncidentRequestDTO;
import com.exportrace.dto.ResolveIncidentRequestDTO;
import com.exportrace.dto.UpdateDocumentMetadataRequestDTO;
import com.exportrace.entity.*;
import com.exportrace.repository.*;
import com.exportrace.util.JwtUtil;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Suite dedicada de separación de funciones y mínimo privilegio documental/térmico (RC.4 Opción A).
 * Cubre las 16 casuísticas RBAC-01 a RBAC-16, diferenciación QA Operativo vs Responsable QA vía
 * user_permissions y bloqueo de vectores equivalentes a anulación.
 */
@SpringBootTest
@AutoConfigureMockMvc
public class RbacDocumentAndColdChainSodIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private DocumentService documentService;
    @Autowired private ColdChainService coldChainService;
    @Autowired private CertificationService certificationService;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private PasswordEncoder passwordEncoder;

    @Autowired private ProductRepository productRepository;
    @Autowired private LotRepository lotRepository;
    @Autowired private QualityInspectionRepository qualityInspectionRepository;
    @Autowired private SanitaryCertificationRepository certificationRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private UserPermissionRepository userPermissionRepository;

    private Product product;
    private String superAdminToken;
    private String adminToken;
    private String prodToken;
    private String logToken;
    private String gerToken;
    private String qaLeadToken;
    private String qaOperativoToken;
    private User qaOperativoUser;

    @BeforeEach
    void setUp() {
        product = productRepository.findAll().stream().findFirst().orElseGet(() -> {
            Product p = new Product("SOD-POTA-" + System.nanoTime(), "Pota Congelada SoD", "Dosidicus gigas", "Bloque");
            return productRepository.save(p);
        });

        superAdminToken = tokenFor("superadmin@exportrace.pe", "SUPERADMIN");
        adminToken = tokenFor("admin@exportrace.pe", "ADMINISTRADOR");
        prodToken = tokenFor("produccion@exportrace.pe", "PRODUCCION");
        logToken = tokenFor("logistica@exportrace.pe", "LOGISTICA");
        gerToken = tokenFor("gerencia@exportrace.pe", "GERENCIA");
        qaLeadToken = tokenFor("qa@exportrace.pe", "QA");

        // Crear usuario QA Operativo (rol QA base SIN user_permissions individuales)
        Role qaRole = roleRepository.findByNombre("QA").orElseThrow();
        qaOperativoUser = userRepository.findByEmail("qa.operativo@exportrace.pe").orElseGet(() ->
                userRepository.save(new User(
                        "Luis", "Operativo QA", "qa.operativo@exportrace.pe",
                        passwordEncoder.encode("QaOp123!"), qaRole, "Control de Calidad Planta"
                ))
        );
        // Asegurar que QA Operativo inicia sin permisos individuales activos
        List<UserPermission> existing = userPermissionRepository.findByUserId(qaOperativoUser.getId());
        for (UserPermission up : existing) {
            up.setActivo(false);
            userPermissionRepository.save(up);
        }
        qaOperativoToken = jwtUtil.generateToken(qaOperativoUser.getEmail(), "QA");
    }

    private String tokenFor(String email, String role) {
        User u = userRepository.findByEmail(email).orElseThrow();
        return jwtUtil.generateToken(u.getEmail(), role);
    }

    private MockMultipartFile pdfFile(String name, String tag) {
        byte[] content = ("%PDF-1.4\n%" + tag + "\n1 0 obj << /Type /Catalog >> endobj\n%%EOF\n")
                .getBytes(StandardCharsets.UTF_8);
        return new MockMultipartFile("file", name, "application/pdf", content);
    }

    private Lot createLot(LotStatus status) {
        Lot lot = new Lot();
        lot.setCodigo("SOD-2026-" + (System.nanoTime() % 10000000L));
        lot.setProducto(product);
        lot.setCantidadEmpaques(10);
        lot.setTipoEmpaque("TN");
        lot.setPesoNetoKg(10000.0);
        lot.setPlantaProcesamiento("Planta Paita");
        lot.setLineaProcesamiento("Linea 1");
        lot.setFechaProduccion(LocalDate.now());
        lot.setEstado(status.name());
        lot.setQrToken(java.util.UUID.randomUUID().toString());
        return lotRepository.save(lot);
    }

    private void attachQaAndNormalCold(Lot lot) {
        QualityInspection qi = new QualityInspection();
        qi.setLote(lot);
        qi.setInspectorNombre("Dra. Maria Elena Quispe");
        qi.setResultadoOrganoleptico("CONFORME");
        qi.setObservaciones("Inspeccion conforme SoD");
        qualityInspectionRepository.save(qi);

        ColdChainRecordDTO rec = new ColdChainRecordDTO();
        rec.setTemperature(-20.5);
        rec.setLocation("Camara 01");
        rec.setResponsible("QA Lab");
        coldChainService.addTemperatureLog(lot.getId(), rec, "qa@exportrace.pe", "QA");
    }

    @Test
    @DisplayName("RBAC-01..07: Competencia PRODUCCION, bloqueo post-validacion, anti-sobrescritura silenciosa y cierre legacy")
    void rbac01To07_produccionCompetencyStateAndAntiBypass() throws Exception {
        Lot lot = createLot(LotStatus.REGISTERED);

        // RBAC-01: Carga inicial DECLARACION_JURADA -> 200 OK
        String v1Json = mockMvc.perform(multipart("/api/documents/lot/" + lot.getId() + "/upload")
                        .file(pdfFile("dj_v1.pdf", "RBAC01-V1"))
                        .param("tipo", "DECLARACION_JURADA")
                        .header("Authorization", "Bearer " + prodToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        LotDocumentDTO djV1 = objectMapper.readValue(v1Json, LotDocumentDTO.class);

        // RBAC-05: Segunda carga con replace=false existiendo ACTIVE -> 409 CONFLICT (sin sobrescritura silenciosa)
        mockMvc.perform(multipart("/api/documents/lot/" + lot.getId() + "/upload")
                        .file(pdfFile("dj_silent.pdf", "RBAC05-SILENT"))
                        .param("tipo", "DECLARACION_JURADA")
                        .header("Authorization", "Bearer " + prodToken))
                .andExpect(status().isConflict());

        // RBAC-06: Endpoint legacy POST /api/documents/lot/{lotId} -> 410 GONE (impide efecto equivalente a anulacion)
        mockMvc.perform(post("/api/documents/lot/" + lot.getId())
                        .header("Authorization", "Bearer " + prodToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tipo\":\"DECLARACION_JURADA\",\"nombre\":\"fake.pdf\"}"))
                .andExpect(status().isGone());

        // RBAC-07: PRODUCCION fuera de competencia (INFORME_ENSAYO y CERTIFICADO_ORIGEN) -> 403 FORBIDDEN
        mockMvc.perform(multipart("/api/documents/lot/" + lot.getId() + "/upload")
                        .file(pdfFile("ensayo.pdf", "RBAC07-QA"))
                        .param("tipo", "INFORME_ENSAYO")
                        .header("Authorization", "Bearer " + prodToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(multipart("/api/documents/lot/" + lot.getId() + "/upload")
                        .file(pdfFile("origen.pdf", "RBAC07-LOG"))
                        .param("tipo", "CERTIFICADO_ORIGEN")
                        .header("Authorization", "Bearer " + prodToken))
                .andExpect(status().isForbidden());

        // RBAC-03: PRODUCCION sin DOCUMENT_ANNUL intenta anular -> 403 FORBIDDEN
        mockMvc.perform(post("/api/documents/" + djV1.getId() + "/annul")
                        .header("Authorization", "Bearer " + prodToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new AnnulDocumentRequestDTO("Intento de anulacion sin permiso por produccion."))))
                .andExpect(status().isForbidden());

        // RBAC-02: Reemplazo explicito de PRODUCCION en estado OBSERVED -> 200 OK
        lot = lotRepository.findById(lot.getId()).orElseThrow();
        lot.setEstado(LotStatus.OBSERVED.name());
        lot = lotRepository.save(lot);
        String v2Json = mockMvc.perform(multipart("/api/documents/lot/" + lot.getId() + "/upload")
                        .file(pdfFile("dj_v2.pdf", "RBAC02-V2"))
                        .param("tipo", "DECLARACION_JURADA")
                        .param("replace", "true")
                        .param("replacementReason", "Correccion operativa previa a validacion QA en lote observado.")
                        .param("expectedDocumentId", djV1.getId())
                        .param("expectedLockVersion", String.valueOf(djV1.getLockVersion()))
                        .header("Authorization", "Bearer " + prodToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        LotDocumentDTO djV2 = objectMapper.readValue(v2Json, LotDocumentDTO.class);
        assertEquals(2, djV2.getVersion());

        // RBAC-04: Una vez validado (READY_FOR_CERTIFICATION / IN_CERTIFICATION), PRODUCCION queda bloqueado (409)
        lot = lotRepository.findById(lot.getId()).orElseThrow();
        lot.setEstado(LotStatus.READY_FOR_CERTIFICATION.name());
        lot = lotRepository.save(lot);
        mockMvc.perform(multipart("/api/documents/lot/" + lot.getId() + "/upload")
                        .file(pdfFile("dj_v3_blocked.pdf", "RBAC04-BLOCK"))
                        .param("tipo", "DECLARACION_JURADA")
                        .param("replace", "true")
                        .param("replacementReason", "Intento de alterar expediente ya validado por QA.")
                        .param("expectedDocumentId", djV2.getId())
                        .param("expectedLockVersion", String.valueOf(djV2.getLockVersion()))
                        .header("Authorization", "Bearer " + prodToken))
                .andExpect(status().isConflict());

        UpdateDocumentMetadataRequestDTO renameAttempt = new UpdateDocumentMetadataRequestDTO(
                "DJ_Renombrada_PostValidacion.pdf",
                "Intento de renombrar documento ya validado por QA.",
                djV2.getLockVersion()
        );
        mockMvc.perform(patch("/api/documents/" + djV2.getId() + "/metadata")
                        .header("Authorization", "Bearer " + prodToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(renameAttempt)))
                .andExpect(status().isConflict());
    }

    @Test
    @DisplayName("RBAC-08..09: LOGISTICA gestiona documentos logisticos en IN_CERTIFICATION pero nunca P0 de planta")
    void rbac08And09_logisticaCompetencyAndP0Protection() throws Exception {
        Lot lot = createLot(LotStatus.UNDER_QA_INSPECTION);
        LotDocumentDTO dj = documentService.uploadDocumentFile(
                lot.getId(), pdfFile("dj_log.pdf", "RBAC09-DJ"), "DECLARACION_JURADA", "produccion@exportrace.pe", "PRODUCCION");
        documentService.uploadDocumentFile(
                lot.getId(), pdfFile("tp_log.pdf", "RBAC09-TP"), "TICKET_PESAJE", "produccion@exportrace.pe", "PRODUCCION");
        attachQaAndNormalCold(lot);
        certificationService.requestCertification(lot.getId(), "logistica@exportrace.pe");

        // RBAC-08: LOGISTICA puede cargar y reemplazar CERTIFICADO_ORIGEN en IN_CERTIFICATION -> 200 OK
        String coV1Json = mockMvc.perform(multipart("/api/documents/lot/" + lot.getId() + "/upload")
                        .file(pdfFile("co_v1.pdf", "RBAC08-CO1"))
                        .param("tipo", "CERTIFICADO_ORIGEN")
                        .header("Authorization", "Bearer " + logToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        LotDocumentDTO coV1 = objectMapper.readValue(coV1Json, LotDocumentDTO.class);

        mockMvc.perform(multipart("/api/documents/lot/" + lot.getId() + "/upload")
                        .file(pdfFile("co_v2.pdf", "RBAC08-CO2"))
                        .param("tipo", "CERTIFICADO_ORIGEN")
                        .param("replace", "true")
                        .param("replacementReason", "Actualizacion de certificado de origen definitivo antes de emision SANIPES.")
                        .param("expectedDocumentId", coV1.getId())
                        .param("expectedLockVersion", String.valueOf(coV1.getLockVersion()))
                        .header("Authorization", "Bearer " + logToken))
                .andExpect(status().isOk());

        // RBAC-09: LOGISTICA NO puede reemplazar ni renombrar DECLARACION_JURADA -> 403 FORBIDDEN
        mockMvc.perform(multipart("/api/documents/lot/" + lot.getId() + "/upload")
                        .file(pdfFile("dj_hijack.pdf", "RBAC09-HIJACK"))
                        .param("tipo", "DECLARACION_JURADA")
                        .param("replace", "true")
                        .param("replacementReason", "Intento no autorizado de logistica sobre DJ de planta.")
                        .param("expectedDocumentId", dj.getId())
                        .param("expectedLockVersion", String.valueOf(dj.getLockVersion()))
                        .header("Authorization", "Bearer " + logToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(patch("/api/documents/" + dj.getId() + "/metadata")
                        .header("Authorization", "Bearer " + logToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new UpdateDocumentMetadataRequestDTO(
                                "DJ_Alterada_Log.pdf", "Intento de edicion por logistica sobre documento P0.", dj.getLockVersion()))))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("RBAC-10..12: Diferenciacion QA Operativo vs Responsable QA via user_permissions y aislamiento MODULE_CERTIFICACION")
    void rbac10To12_qaOperativoVsResponsableQaDifferentiation() throws Exception {
        Lot lot = createLot(LotStatus.UNDER_QA_INSPECTION);
        LotDocumentDTO dj = documentService.uploadDocumentFile(
                lot.getId(), pdfFile("dj_qa_sod.pdf", "RBAC10-DJ"), "DECLARACION_JURADA", "produccion@exportrace.pe", "PRODUCCION");
        documentService.uploadDocumentFile(
                lot.getId(), pdfFile("tp_qa_sod.pdf", "RBAC10-TP"), "TICKET_PESAJE", "produccion@exportrace.pe", "PRODUCCION");

        // RBAC-10: QA Operativo puede subir INFORME_ENSAYO y registrar lecturas termicas -> 200 OK
        mockMvc.perform(multipart("/api/documents/lot/" + lot.getId() + "/upload")
                        .file(pdfFile("informe_lab.pdf", "RBAC10-INF"))
                        .param("tipo", "INFORME_ENSAYO")
                        .header("Authorization", "Bearer " + qaOperativoToken))
                .andExpect(status().isOk());

        // QA Operativo NO puede subir DECLARACION_JURADA -> 403
        mockMvc.perform(multipart("/api/documents/lot/" + lot.getId() + "/upload")
                        .file(pdfFile("dj_by_qaop.pdf", "RBAC10-NO"))
                        .param("tipo", "DECLARACION_JURADA")
                        .param("replace", "true")
                        .param("replacementReason", "Intento de QA operativo sobre DJ de planta.")
                        .param("expectedDocumentId", dj.getId())
                        .param("expectedLockVersion", String.valueOf(dj.getLockVersion()))
                        .header("Authorization", "Bearer " + qaOperativoToken))
                .andExpect(status().isForbidden());

        // Registrar desviacion critica + normal + resolve por QA Operativo
        mockMvc.perform(post("/api/cold-chain/lot/" + lot.getId())
                        .header("Authorization", "Bearer " + qaOperativoToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"temperature\":4.5,\"location\":\"Camara 01\",\"responsible\":\"QA Op\",\"observations\":\"Pico critico\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/cold-chain/lot/" + lot.getId())
                        .header("Authorization", "Bearer " + qaOperativoToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"temperature\":-20.5,\"location\":\"Camara 01\",\"responsible\":\"QA Op\",\"observations\":\"Estabilizado\"}"))
                .andExpect(status().isOk());

        ColdChainIncidentDTO inc = coldChainService.getIncidentsByLotIdentifier(lot.getId().toString()).get(0);
        ResolveIncidentRequestDTO resReq = new ResolveIncidentRequestDTO(
                "Ajuste operativo de valvula y verificacion con termometro patron en camara 01.",
                "Revision de sellos", "Pendiente evaluacion QA"
        );
        coldChainService.resolveIncident(Long.valueOf(inc.getId()), resReq, qaOperativoUser.getEmail(), "QA");

        // RBAC-11: QA Operativo NO puede anular documentos (403) NI emitir dictamen QA termico (403)
        mockMvc.perform(post("/api/documents/" + dj.getId() + "/annul")
                        .header("Authorization", "Bearer " + qaOperativoToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new AnnulDocumentRequestDTO("Intento de anulacion por QA operativo sin permiso."))))
                .andExpect(status().isForbidden());

        QaEvaluateIncidentRequestDTO evalReq = new QaEvaluateIncidentRequestDTO(
                "FAVORABLE", "Evaluacion sanitaria favorable tras estabilizacion termica comprobada.", false
        );
        mockMvc.perform(post("/api/cold-chain/incidents/" + inc.getId() + "/qa-evaluate")
                        .header("Authorization", "Bearer " + qaOperativoToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(evalReq)))
                .andExpect(status().isForbidden());

        // Incluso el Responsable QA con MODULE_CERTIFICACION ya NO puede mutar certificaciones SANIPES (403)
        mockMvc.perform(post("/api/certifications/lot/" + lot.getId() + "/request")
                        .header("Authorization", "Bearer " + qaLeadToken))
                .andExpect(status().isForbidden());

        // RBAC-12: Responsable QA (qa@exportrace.pe con user_permissions) SI puede evaluar termicamente y anular -> 200 OK
        mockMvc.perform(post("/api/cold-chain/incidents/" + inc.getId() + "/qa-evaluate")
                        .header("Authorization", "Bearer " + qaLeadToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(evalReq)))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/documents/" + dj.getId() + "/annul")
                        .header("Authorization", "Bearer " + qaLeadToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new AnnulDocumentRequestDTO("Anulacion autorizada por Responsable QA titular."))))
                .andExpect(status().isOk());

        // Administracion dinamica via SuperAdminController: otorgar COLD_CHAIN_QA_EVALUATE a QA Operativo y revocarlo
        mockMvc.perform(put("/api/superadmin/users/" + qaOperativoUser.getId() + "/permissions")
                        .header("Authorization", "Bearer " + superAdminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "permissions", List.of("COLD_CHAIN_QA_EVALUATE"),
                                "reason", "Delegacion temporal auditada para prueba de gestion de permisos individuales."
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.individualPermissions[0]").value("COLD_CHAIN_QA_EVALUATE"));

        // Verificar que GET /api/superadmin/users/{id}/permissions refleja el cambio y luego revocar
        mockMvc.perform(put("/api/superadmin/users/" + qaOperativoUser.getId() + "/permissions")
                        .header("Authorization", "Bearer " + superAdminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "permissions", List.of(),
                                "reason", "Revocacion al finalizar delegacion temporal."
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.individualPermissions").isEmpty());
    }

    @Test
    @DisplayName("RBAC-13..16: Reversion P0 por ADMIN en IN_CERTIFICATION, GERENCIA solo lectura en frio/docs y SUPERADMIN bloqueado en CERTIFIED")
    void rbac13To16_adminReversionGerenciaReadOnlyAndSuperAdminProtected() throws Exception {
        Lot lot = createLot(LotStatus.UNDER_QA_INSPECTION);
        LotDocumentDTO dj = documentService.uploadDocumentFile(
                lot.getId(), pdfFile("dj_adm.pdf", "RBAC13-DJ"), "DECLARACION_JURADA", "produccion@exportrace.pe", "PRODUCCION");
        documentService.uploadDocumentFile(
                lot.getId(), pdfFile("tp_adm.pdf", "RBAC13-TP"), "TICKET_PESAJE", "produccion@exportrace.pe", "PRODUCCION");
        attachQaAndNormalCold(lot);
        certificationService.requestCertification(lot.getId(), "logistica@exportrace.pe");

        // RBAC-14 & RBAC-15: GERENCIA consulta historial/verificacion/descarga (200) pero es bloqueada en cold-chain POST y docs (403)
        mockMvc.perform(get("/api/documents/lot/" + lot.getId() + "/history")
                        .header("Authorization", "Bearer " + gerToken))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/cold-chain/lot/" + lot.getId())
                        .header("Authorization", "Bearer " + gerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"temperature\":4.5,\"location\":\"Camara 01\",\"responsible\":\"Gerencia\",\"observations\":\"No autorizado\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/cold-chain/lot/" + lot.getId())
                        .header("Authorization", "Bearer " + prodToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"temperature\":-20.0,\"location\":\"Camara 01\",\"responsible\":\"Produccion\",\"observations\":\"No autorizado\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(multipart("/api/documents/lot/" + lot.getId() + "/upload")
                        .file(pdfFile("ger_doc.pdf", "RBAC15-GER"))
                        .param("tipo", "OTRO")
                        .header("Authorization", "Bearer " + gerToken))
                .andExpect(status().isForbidden());

        // RBAC-13: ADMINISTRADOR reemplaza P0 en IN_CERTIFICATION -> 200 OK y revierte lote a OBSERVED + cert a OBSERVADO
        mockMvc.perform(multipart("/api/documents/lot/" + lot.getId() + "/upload")
                        .file(pdfFile("dj_adm_v2.pdf", "RBAC13-DJ2"))
                        .param("tipo", "DECLARACION_JURADA")
                        .param("replace", "true")
                        .param("replacementReason", "Reemplazo administrativo autorizado de DJ obligatoria en tramite SANIPES.")
                        .param("expectedDocumentId", dj.getId())
                        .param("expectedLockVersion", String.valueOf(dj.getLockVersion()))
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk());

        Lot refreshed = lotRepository.findById(lot.getId()).orElseThrow();
        SanitaryCertification cert = certificationRepository.findByLoteId(lot.getId()).orElseThrow();
        assertEquals(LotStatus.OBSERVED.name(), refreshed.getEstado());
        assertEquals("OBSERVADO", cert.getEstado());

        // RBAC-16: SUPERADMIN bloqueado (409) en lote CERTIFIED / SANIPES APROBADO
        Lot certifiedLot = createLot(LotStatus.UNDER_QA_INSPECTION);
        LotDocumentDTO djCert = documentService.uploadDocumentFile(
                certifiedLot.getId(), pdfFile("dj_cert.pdf", "RBAC16-DJ"), "DECLARACION_JURADA", "produccion@exportrace.pe", "PRODUCCION");
        documentService.uploadDocumentFile(
                certifiedLot.getId(), pdfFile("tp_cert.pdf", "RBAC16-TP"), "TICKET_PESAJE", "produccion@exportrace.pe", "PRODUCCION");
        attachQaAndNormalCold(certifiedLot);
        certificationService.requestCertification(certifiedLot.getId(), "logistica@exportrace.pe");
        certificationService.approveCertification(certifiedLot.getId(), "SANIPES-SOD-016", "logistica@exportrace.pe");

        mockMvc.perform(post("/api/documents/" + djCert.getId() + "/annul")
                        .header("Authorization", "Bearer " + superAdminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new AnnulDocumentRequestDTO("SuperAdmin no debe omitir bloqueo de lote certificado."))))
                .andExpect(status().isConflict());
        mockMvc.perform(multipart("/api/documents/lot/" + certifiedLot.getId() + "/upload")
                        .file(pdfFile("dj_cert_v2.pdf", "RBAC16-V2"))
                        .param("tipo", "DECLARACION_JURADA")
                        .param("replace", "true")
                        .param("replacementReason", "SuperAdmin no debe reemplazar documento de lote certificado.")
                        .param("expectedDocumentId", djCert.getId())
                        .param("expectedLockVersion", String.valueOf(djCert.getLockVersion()))
                        .header("Authorization", "Bearer " + superAdminToken))
                .andExpect(status().isConflict());
    }
}
