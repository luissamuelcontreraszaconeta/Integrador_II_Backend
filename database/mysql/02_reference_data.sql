-- ============================================================================
-- EXPORTRACE - FASE DB-3: DATOS DE REFERENCIA IDEMPOTENTES (MYSQL 8.0+)
-- Archivo: database/mysql/02_reference_data.sql
-- Incluye únicamente catálogos, módulos, roles, permisos, matriz RBAC,
-- políticas de sesión por rol y catálogo base de productos.
-- NO incluye datos transaccionales (lotes, inspecciones, tickets, sesiones, auditoría).
-- ============================================================================

SET NAMES utf8mb4;

-- ----------------------------------------------------------------------------
-- 1. Módulos del Sistema (10 módulos)
-- ----------------------------------------------------------------------------
INSERT INTO `modules` (`id`, `codigo`, `nombre`, `descripcion`, `ruta`, `icono`, `orden`, `activo`) VALUES
(1, 'DASHBOARD', 'Panel Principal', 'Dashboards y visualizaciones generales', '/dashboard', 'LayoutDashboard', 1, 1),
(2, 'LOTES', 'Gestión de Lotes', 'Registro y consulta de lotes de producción', '/lots', 'PackageCheck', 2, 1),
(3, 'CALIDAD', 'QualityTrac (QA)', 'Inspección organoléptica y evaluación de calidad', '/quality', 'ShieldCheck', 3, 1),
(4, 'FRIO', 'Cadena de Frío', 'Monitoreo y registro de temperaturas frigoríficas', '/quality/coldchain', 'Thermometer', 4, 1),
(5, 'LOGISTICA', 'LogisTrac Comex', 'Gestión logística de exportación y DUA', '/logistics', 'FileSpreadsheet', 5, 1),
(6, 'CERTIFICACION', 'Certificación SANIPES', 'Expedientes digitales y certificados sanitarios', '/certification', 'Award', 6, 1),
(7, 'DESPACHO', 'Autorización Despacho', 'Control de precintos, contenedores y salida', '/dispatch', 'Truck', 7, 1),
(8, 'GERENCIA', 'Supervisión Gerencial', 'KPIs consolidados e indicadores ejecutivos', '/management', 'BarChart3', 8, 1),
(9, 'ADMINISTRACION', 'Administración del Sistema', 'Gestión de usuarios, roles, permisos y módulos', '/admin', 'Sliders', 9, 1),
(10, 'AUDITORIA', 'Auditoría & Trazabilidad', 'Historial de actividad y registros inmutables', '/admin/audit', 'History', 10, 1)
ON DUPLICATE KEY UPDATE
    `nombre` = VALUES(`nombre`),
    `descripcion` = VALUES(`descripcion`),
    `ruta` = VALUES(`ruta`),
    `icono` = VALUES(`icono`),
    `orden` = VALUES(`orden`),
    `activo` = VALUES(`activo`);

-- ----------------------------------------------------------------------------
-- 2. Roles del Sistema (6 roles)
-- ----------------------------------------------------------------------------
INSERT INTO `roles` (`id`, `nombre`, `descripcion`, `activo`) VALUES
(1, 'ADMINISTRADOR', 'Administrador total del sistema', 1),
(2, 'PRODUCCION', 'Operaciones y registro de producción', 1),
(3, 'QA', 'Control de calidad e inspecciones sanitarias', 1),
(4, 'LOGISTICA', 'Gestión de cert. SANIPES y despachos', 1),
(5, 'GERENCIA', 'Auditoría, trazabilidad y supervisión general', 1),
(6, 'SUPERADMIN', 'Administrador técnico de la plataforma ExporTrace', 1)
ON DUPLICATE KEY UPDATE
    `descripcion` = VALUES(`descripcion`),
    `activo` = VALUES(`activo`);

-- ----------------------------------------------------------------------------
-- 3. Permisos Granulares (23 permisos)
-- ----------------------------------------------------------------------------
INSERT INTO `permissions` (`id`, `codigo`, `nombre`, `descripcion`, `module_id`, `activo`) VALUES
(1, 'USERS_VIEW', 'Ver Usuarios', 'Permite listar y ver detalles de usuarios', 9, 1),
(2, 'USERS_CREATE', 'Crear Usuarios', 'Permite registrar nuevos usuarios en el sistema', 9, 1),
(3, 'USERS_UPDATE', 'Actualizar Usuarios', 'Permite editar datos y roles de usuarios', 9, 1),
(4, 'USERS_DISABLE', 'Desactivar Usuarios', 'Permite habilitar y deshabilitar cuentas', 9, 1),
(5, 'USERS_RESET_PASSWORD', 'Restablecer Contraseña', 'Permite reiniciar credenciales de acceso', 9, 1),
(6, 'ROLES_VIEW', 'Ver Roles', 'Permite consultar roles y permisos', 9, 1),
(7, 'ROLES_MANAGE', 'Gestionar Roles', 'Permite configurar la matriz de permisos por rol', 9, 1),
(8, 'ADMIN_DASHBOARD_VIEW', 'Dashboard Admin', 'Permite acceder al panel administrativo y métricas del sistema', 9, 1),
(9, 'LOTS_VIEW', 'Ver Lotes', 'Permite visualizar el catálogo y detalle de lotes', 2, 1),
(10, 'LOTS_CREATE', 'Crear Lotes', 'Permite registrar nuevos lotes de materia prima', 2, 1),
(11, 'LOTS_UPDATE', 'Editar Lotes', 'Permite actualizar información de lotes', 2, 1),
(12, 'QUALITY_VIEW', 'Ver Calidad', 'Permite consultar dictámenes de calidad e inspecciones', 3, 1),
(13, 'QUALITY_MANAGE', 'Gestionar Calidad', 'Permite realizar y registrar inspecciones organolépticas', 3, 1),
(14, 'COLD_CHAIN_VIEW', 'Ver Cadena de Frío', 'Permite consultar registros de temperatura', 4, 1),
(15, 'COLD_CHAIN_MANAGE', 'Gestionar Cadena de Frío', 'Permite registrar y validar temperaturas de congelamiento', 4, 1),
(16, 'LOGISTICS_VIEW', 'Ver Logística', 'Permite consultar estado logístico y DUA', 5, 1),
(17, 'LOGISTICS_MANAGE', 'Gestionar Logística', 'Permite gestionar despachos y DUA', 5, 1),
(18, 'CERTIFICATION_VIEW', 'Ver Certificación', 'Permite ver expedientes y certificados SANIPES', 6, 1),
(19, 'CERTIFICATION_MANAGE', 'Gestionar Certificación', 'Permite tramitar y registrar certificados sanitarios', 6, 1),
(20, 'DISPATCH_VIEW', 'Ver Despachos', 'Permite consultar programaciones de embarque', 7, 1),
(21, 'DISPATCH_MANAGE', 'Gestionar Despachos', 'Permite autorizar salidas y precintado de contenedores', 7, 1),
(22, 'EXECUTIVE_DASHBOARD_VIEW', 'Dashboard Ejecutivo', 'Permite ver métricas consolidadas de gerencia', 8, 1),
(23, 'AUDIT_VIEW', 'Ver Auditoría', 'Permite consultar la bitácora inmutable de eventos', 10, 1)
ON DUPLICATE KEY UPDATE
    `nombre` = VALUES(`nombre`),
    `descripcion` = VALUES(`descripcion`),
    `module_id` = VALUES(`module_id`),
    `activo` = VALUES(`activo`);

-- ----------------------------------------------------------------------------
-- 4. Matriz Role <-> Permissions (63 asignaciones)
-- ----------------------------------------------------------------------------
INSERT IGNORE INTO `role_permissions` (`role_id`, `permission_id`) VALUES
-- SUPERADMIN (role_id = 6): Todos los permisos (1..23)
(6, 1), (6, 2), (6, 3), (6, 4), (6, 5), (6, 6), (6, 7), (6, 8), (6, 9), (6, 10),
(6, 11), (6, 12), (6, 13), (6, 14), (6, 15), (6, 16), (6, 17), (6, 18), (6, 19), (6, 20),
(6, 21), (6, 22), (6, 23),
-- ADMINISTRADOR (role_id = 1): 14 permisos
(1, 1), (1, 2), (1, 3), (1, 4), (1, 6), (1, 8), (1, 9), (1, 12), (1, 14), (1, 16),
(1, 18), (1, 20), (1, 22), (1, 23),
-- PRODUCCION (role_id = 2): 4 permisos
(2, 9), (2, 10), (2, 11), (2, 12),
-- QA (role_id = 3): 6 permisos
(3, 9), (3, 12), (3, 13), (3, 14), (3, 15), (3, 18),
-- LOGISTICA (role_id = 4): 8 permisos
(4, 9), (4, 14), (4, 16), (4, 17), (4, 18), (4, 19), (4, 20), (4, 21),
-- GERENCIA (role_id = 5): 8 permisos
(5, 9), (5, 12), (5, 14), (5, 16), (5, 18), (5, 20), (5, 22), (5, 23);

-- ----------------------------------------------------------------------------
-- 5. Políticas de Sesión por Rol (6 políticas)
-- ----------------------------------------------------------------------------
INSERT INTO `session_policies` (`id`, `role`, `idle_timeout_minutes`, `absolute_timeout_minutes`, `warning_before_minutes`, `enabled`, `updated_by`, `updated_at`) VALUES
(1, 'SUPERADMIN', 15, 120, 2, 1, 'SYSTEM_INIT', CURRENT_TIMESTAMP(6)),
(2, 'ADMINISTRADOR', 20, 240, 2, 1, 'SYSTEM_INIT', CURRENT_TIMESTAMP(6)),
(3, 'QA', 30, 360, 2, 1, 'SYSTEM_INIT', CURRENT_TIMESTAMP(6)),
(4, 'PRODUCCION', 60, 480, 5, 1, 'SYSTEM_INIT', CURRENT_TIMESTAMP(6)),
(5, 'LOGISTICA', 45, 480, 5, 1, 'SYSTEM_INIT', CURRENT_TIMESTAMP(6)),
(6, 'GERENCIA', 30, 240, 2, 1, 'SYSTEM_INIT', CURRENT_TIMESTAMP(6))
ON DUPLICATE KEY UPDATE
    `idle_timeout_minutes` = VALUES(`idle_timeout_minutes`),
    `absolute_timeout_minutes` = VALUES(`absolute_timeout_minutes`),
    `warning_before_minutes` = VALUES(`warning_before_minutes`),
    `enabled` = VALUES(`enabled`);

-- ----------------------------------------------------------------------------
-- 6. Catálogo Base de Productos (4 productos)
-- ----------------------------------------------------------------------------
INSERT INTO `products` (`id`, `codigo`, `nombre`, `especie`, `nombre_cientifico`, `descripcion`, `tipo_procesamiento`, `unidad_medida`, `tipo_conservacion`, `temp_optima_min`, `temp_optima_max`, `temp_warning_max`, `temp_critica_max`, `activo`) VALUES
(1, 'POTA_CONGELADA_BLOCK', 'Pota congelada en bloques (Giant Squid Blocks)', 'Pota congelada en bloques (Giant Squid Blocks)', 'Dosidicus gigas', 'Bloques congelados de potera -40°C', 'Bloque Congelado Rápido (-40°C)', 'TN', 'CONGELADO', -25.0, -18.0, -15.0, -15.0, 1),
(2, 'POTA_ANILLOS_IQF', 'Anillos de pota IQF', 'Anillos de pota IQF', 'Dosidicus gigas', 'Anillos de pota congelados individualmente', 'Bloque Congelado Rápido (-40°C)', 'TN', 'CONGELADO', -25.0, -18.0, -15.0, -15.0, 1),
(3, 'LANGOSTINO_ENTERO', 'Langostino entero congelado', 'Langostino entero congelado', 'Penaeus vannamei', 'Langostino entero de acuicultura Paita', 'Bloque Congelado Rápido (-40°C)', 'TN', 'CONGELADO', -25.0, -18.0, -15.0, -15.0, 1),
(4, 'CONCHA_DE_ABANICO', 'Concha de abanico con coral', 'Concha de abanico con coral', 'Argopecten purpuratus', 'Valvas de abanico frescas de exportación', 'Bloque Congelado Rápido (-40°C)', 'TN', 'CONGELADO', -25.0, -18.0, -15.0, -15.0, 1)
ON DUPLICATE KEY UPDATE
    `nombre` = VALUES(`nombre`),
    `especie` = VALUES(`especie`),
    `nombre_cientifico` = VALUES(`nombre_cientifico`),
    `descripcion` = VALUES(`descripcion`),
    `activo` = VALUES(`activo`);
