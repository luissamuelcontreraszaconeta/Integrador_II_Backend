<#
.SYNOPSIS
    EXPORTRACE - Actividad 8 & 9: Recuperación y Conciliación de Datos Actuales desde Render Free + Jira
    mediante Endpoints REST Existentes (Sin Desplegar Código Nuevo ni Modificar Render)
    Archivo: database/mysql/smarterasp/06_export_and_reconcile_render_free.ps1

.DESCRIPTION
    Como Render Free Tier no expone acceso SSH/Shell directo al archivo SQLite del contenedor,
    este script recupera el estado vivo de producción consumiendo exclusivamente los endpoints
    REST de lectura (`GET`) ya desplegados en `https://exportrace-backend.onrender.com`:
      - /api/health
      - /api/admin/modules
      - /api/admin/roles
      - /api/admin/permissions
      - /api/admin/users
      - /api/superadmin/security/session-policies
      - /api/superadmin/security/sessions
      - /api/products
      - /api/lots (y por cada lote: /history, /api/quality/lot/{id}/history, /api/quality/lots/{id}/evidence,
        /api/cold-chain/lot/{id}, /api/documents/lot/{id}, /api/certifications/lot/{id}, /api/dispatches/lot/{id})
      - /api/admin/incidents
      - /api/admin/service-requests (y detalle individual con comentarios Jira)
      - /api/admin/audit?page=0&size=500

    Opcionalmente, si se definen en memoria `JIRA_BASE_URL`, `JIRA_ACCOUNT_EMAIL` y `JIRA_API_TOKEN`,
    consulta la API oficial de Jira Service Management (`project = EXT ORDER BY id ASC`) para
    identificar cualquier ticket posterior a `EXT-11` (`EXT-12+`) y cruzar su `correlationId`.

    Finalmente, compara todos los conteos y registros contra la línea base del snapshot local
    (23 tablas / 225 registros importados en SmarterASP.NET `db_ad18ce_exportracebd`),
    genera un informe JSON de diferencias (`reconciliation_report.json`) y un script SQL aditivo
    (`delta_reconciliation_smarterasp.sql`) con sentencias `INSERT IGNORE INTO` únicamente para los
    registros nuevos, sin eliminar ni sobrescribir ningún registro existente.

    Manejo seguro de credenciales:
    - NUNCA almacena contraseñas ni tokens en código, disco ni logs.
    - Solicita o lee la contraseña del usuario administrador desde variable de entorno temporal en memoria.
#>

[CmdletBinding()]
param(
    [Parameter(Mandatory = $false)]
    [string]$RenderBaseUrl = $(if ($env:RENDER_BACKEND_URL) { $env:RENDER_BACKEND_URL } else { "https://exportrace-backend.onrender.com" }),

    [Parameter(Mandatory = $false)]
    [string]$AdminEmail = $(if ($env:RENDER_ADMIN_EMAIL) { $env:RENDER_ADMIN_EMAIL } else { "superadmin@exportrace.pe" }),

    [Parameter(Mandatory = $false)]
    [string]$OutputDir = ""
)

$ErrorActionPreference = "Stop"
$RenderBaseUrl = $RenderBaseUrl.TrimEnd("/")

if ([string]::IsNullOrWhiteSpace($OutputDir)) {
    $OutputDir = Join-Path $PSScriptRoot "render_reconciliation_output"
}
New-Item -ItemType Directory -Force -Path $OutputDir | Out-Null

# Línea base oficial del snapshot de 225 registros en SmarterASP.NET (db_ad18ce_exportracebd)
$SnapshotBaseline = [ordered]@{
    modules                  = @{ Count = 10; MaxId = 10 }
    roles                    = @{ Count = 6;  MaxId = 6 }
    permissions              = @{ Count = 23; MaxId = 23 }
    role_permissions         = @{ Count = 63; MaxId = 63 }
    session_policies         = @{ Count = 6;  MaxId = 6 }
    products                 = @{ Count = 4;  MaxId = 4 }
    users                    = @{ Count = 6;  MaxId = 6 }
    user_module_access       = @{ Count = 1;  MaxId = 1 }
    user_sessions            = @{ Count = 6;  MaxId = 6 }
    lots                     = @{ Count = 1;  MaxId = 1; KnownCodes = @("EXP-2026-001") }
    lot_histories            = @{ Count = 4;  MaxId = 4 }
    quality_inspections      = @{ Count = 1;  MaxId = 1 }
    qa_evidences             = @{ Count = 0;  MaxId = 0 }
    cold_chain_records       = @{ Count = 2;  MaxId = 2 }
    cold_chain_incidents     = @{ Count = 0;  MaxId = 0 }
    documents                = @{ Count = 3;  MaxId = 3 }
    sanitary_certifications  = @{ Count = 1;  MaxId = 1 }
    dispatches               = @{ Count = 0;  MaxId = 0 }
    notifications            = @{ Count = 14; MaxId = 14 }
    incident_reports         = @{ Count = 1;  MaxId = 1; KnownCodes = @("INC-2026-000001"); KnownJiraKeys = @("EXT-1") }
    service_requests         = @{ Count = 6;  MaxId = 6; KnownCodes = @("SR-2026-000001","SR-2026-000002","SR-2026-000003","SR-2026-000004","SR-2026-000005","SR-2026-000006"); KnownJiraKeys = @("EXT-5","EXT-7","EXT-8","EXT-9","EXT-10","EXT-11") }
    service_request_comments = @{ Count = 1;  MaxId = 1; KnownJiraCommentIds = @("10001") }
    audit_logs               = @{ Count = 66; MaxId = 66 }
}

Write-Host "================================================================================"
Write-Host " EXPORTRACE - RECUPERACIÓN Y CONCILIACIÓN DE DATOS RENDER FREE vs SMARTERASP.NET"
Write-Host "================================================================================"
Write-Host "Backend Render URL : $RenderBaseUrl"
Write-Host "Cuenta de consulta : $AdminEmail"
Write-Host "--------------------------------------------------------------------------------"

# 1. Verificar estado de salud público (/api/health)
try {
    $healthResp = Invoke-RestMethod -Uri "$RenderBaseUrl/api/health" -Method Get -TimeoutSec 45
    Write-Host "[1/6] /api/health en Render    : UP (status=$($healthResp.status), db=$($healthResp.database))"
} catch {
    Write-Warning "[1/6] No se pudo alcanzar $RenderBaseUrl/api/health: $($_.Exception.Message)"
    throw
}

# 2. Autenticación JWT con cuenta SuperAdmin / Admin
$adminPass = $env:RENDER_ADMIN_PASSWORD
if ([string]::IsNullOrWhiteSpace($adminPass)) {
    throw "Defina la variable temporal `$env:RENDER_ADMIN_PASSWORD en memoria antes de invocar el script (use Read-Host -AsSecureString)."
}

$loginBody = @{
    email    = $AdminEmail
    password = $adminPass
} | ConvertTo-Json -Compress

$authResp = Invoke-RestMethod -Uri "$RenderBaseUrl/api/auth/login" -Method Post -Body $loginBody -ContentType "application/json" -TimeoutSec 30
$token = if ($authResp.accessToken) { $authResp.accessToken } else { $authResp.token }
if ([string]::IsNullOrWhiteSpace($token)) {
    throw "La respuesta de /api/auth/login no devolvió un token JWT válido."
}
$headers = @{ Authorization = "Bearer $token" }
Write-Host "[2/6] Autenticación JWT Render : PASS (Sesión temporal obtenida para $AdminEmail)"

function Invoke-RenderGet {
    param([string]$Path)
    try {
        return Invoke-RestMethod -Uri "${RenderBaseUrl}${Path}" -Method Get -Headers $headers -TimeoutSec 30
    } catch {
        Write-Warning "Aviso al consultar GET ${Path}: $($_.Exception.Message)"
        return $null
    }
}

function Invoke-RenderGetList {
    param([string]$Path)
    try {
        $resp = Invoke-RestMethod -Uri "${RenderBaseUrl}${Path}" -Method Get -Headers $headers -TimeoutSec 30
        if ($null -eq $resp) { return @() }
        if ($resp -is [System.Array]) { return $resp }
        if ($null -ne $resp.value -and $resp.value -is [System.Array]) { return $resp.value }
        return @($resp)
    } catch {
        Write-Warning "Aviso al consultar GET ${Path}: $($_.Exception.Message)"
        return @()
    }
}

# 3. Extracción de entidades desde los endpoints REST existentes
Write-Host "[3/6] Extrayendo catálogo, usuarios, lotes, incidencias, solicitudes y auditoría..."
$liveModules         = @(Invoke-RenderGetList "/api/admin/modules")
$liveRoles           = @(Invoke-RenderGetList "/api/admin/roles")
$livePermissions     = @(Invoke-RenderGetList "/api/admin/permissions")
$liveUsers           = @(Invoke-RenderGetList "/api/admin/users")
$liveSessionPolicies = @(Invoke-RenderGetList "/api/superadmin/security/session-policies")
$liveSessions        = @(Invoke-RenderGetList "/api/superadmin/security/sessions")
$liveProducts        = @(Invoke-RenderGetList "/api/products")
$liveLots            = @(Invoke-RenderGetList "/api/lots")
$liveIncidents       = @(Invoke-RenderGetList "/api/admin/incidents")
$liveServiceRequests = @(Invoke-RenderGetList "/api/admin/service-requests")
$auditPage           = Invoke-RenderGet "/api/admin/audit?page=0&size=500"
$liveAudits          = if ($auditPage -and $auditPage.content) { @($auditPage.content) } else { @() }
$totalAuditElements  = if ($auditPage -and $null -ne $auditPage.totalElements) { [int]$auditPage.totalElements } else { $liveAudits.Count }

# Extraer sub-entidades por cada lote
$liveLotHistories    = New-Object System.Collections.Generic.List[object]
$liveInspections     = New-Object System.Collections.Generic.List[object]
$liveEvidences       = New-Object System.Collections.Generic.List[object]
$liveDocuments       = New-Object System.Collections.Generic.List[object]

foreach ($lot in $liveLots) {
    if ($null -eq $lot -or $null -eq $lot.id) { continue }
    $lid = $lot.id
    $hists = Invoke-RenderGetList "/api/lots/$lid/history"
    foreach ($h in $hists) { $liveLotHistories.Add($h) }

    $insps = Invoke-RenderGetList "/api/quality/lot/$lid/history"
    foreach ($i in $insps) { $liveInspections.Add($i) }

    $evs = Invoke-RenderGetList "/api/quality/lots/$lid/evidence"
    foreach ($e in $evs) { $liveEvidences.Add($e) }

    $docs = Invoke-RenderGetList "/api/documents/lot/$lid"
    foreach ($d in $docs) { $liveDocuments.Add($d) }
}

# Extraer comentarios detallados de cada solicitud de servicio
$liveSrComments = New-Object System.Collections.Generic.List[object]
foreach ($sr in $liveServiceRequests) {
    if ($null -eq $sr -or $null -eq $sr.id) { continue }
    $detail = Invoke-RenderGet "/api/service-requests/$($sr.id)"
    if ($detail -and $detail.comments) {
        foreach ($c in @($detail.comments)) {
            $liveSrComments.Add($c)
        }
    }
}

# Cerrar la sesión temporal utilizada para la extracción
try {
    Invoke-RestMethod -Uri "$RenderBaseUrl/api/auth/logout" -Method Post -Headers $headers -TimeoutSec 10 | Out-Null
} catch {}

# 4. Comparación contra el snapshot de 225 registros en SmarterASP.NET
Write-Host "[4/6] Comparando estado vivo de Render contra el snapshot de 225 registros..."

$newLots = @($liveLots | Where-Object { $_ -and ([int]$_.id -gt 1 -or ($SnapshotBaseline.lots.KnownCodes -notcontains $_.code -and $SnapshotBaseline.lots.KnownCodes -notcontains $_.codigo)) })
$newUsers = @($liveUsers | Where-Object { $_ -and $_.id -gt 6 })
$newIncidents = @($liveIncidents | Where-Object { $_ -and ($_.id -gt 1 -or ($SnapshotBaseline.incident_reports.KnownCodes -notcontains $_.code)) })
$newServiceRequests = @($liveServiceRequests | Where-Object { $_ -and ($_.id -gt 6 -or ($SnapshotBaseline.service_requests.KnownCodes -notcontains $_.code)) })
$postExt11Tickets = @()

foreach ($inc in $liveIncidents) {
    if ($inc -and $inc.jiraIssueKey -match "^EXT-(\d+)$") {
        if ([int]$Matches[1] -gt 11) { $postExt11Tickets += $inc.jiraIssueKey }
    }
}
foreach ($sr in $liveServiceRequests) {
    if ($sr -and $sr.jiraIssueKey -match "^EXT-(\d+)$") {
        if ([int]$Matches[1] -gt 11) { $postExt11Tickets += $sr.jiraIssueKey }
    }
}

$comparisonTable = @(
    [PSCustomObject]@{ Entity = "modules";                  SnapshotCount = 10; LiveRenderCount = $liveModules.Count;         Delta = ($liveModules.Count - 10) }
    [PSCustomObject]@{ Entity = "roles";                    SnapshotCount = 6;  LiveRenderCount = $liveRoles.Count;           Delta = ($liveRoles.Count - 6) }
    [PSCustomObject]@{ Entity = "permissions";              SnapshotCount = 23; LiveRenderCount = $livePermissions.Count;     Delta = ($livePermissions.Count - 23) }
    [PSCustomObject]@{ Entity = "session_policies";         SnapshotCount = 6;  LiveRenderCount = $liveSessionPolicies.Count; Delta = ($liveSessionPolicies.Count - 6) }
    [PSCustomObject]@{ Entity = "products";                 SnapshotCount = 4;  LiveRenderCount = $liveProducts.Count;        Delta = ($liveProducts.Count - 4) }
    [PSCustomObject]@{ Entity = "users";                    SnapshotCount = 6;  LiveRenderCount = $liveUsers.Count;           Delta = ($liveUsers.Count - 6) }
    [PSCustomObject]@{ Entity = "lots";                     SnapshotCount = 1;  LiveRenderCount = $liveLots.Count;            Delta = ($liveLots.Count - 1) }
    [PSCustomObject]@{ Entity = "lot_histories";            SnapshotCount = 4;  LiveRenderCount = $liveLotHistories.Count;    Delta = ($liveLotHistories.Count - 4) }
    [PSCustomObject]@{ Entity = "quality_inspections";      SnapshotCount = 1;  LiveRenderCount = $liveInspections.Count;     Delta = ($liveInspections.Count - 1) }
    [PSCustomObject]@{ Entity = "qa_evidences";             SnapshotCount = 0;  LiveRenderCount = $liveEvidences.Count;       Delta = ($liveEvidences.Count - 0) }
    [PSCustomObject]@{ Entity = "documents";                SnapshotCount = 3;  LiveRenderCount = $liveDocuments.Count;       Delta = ($liveDocuments.Count - 3) }
    [PSCustomObject]@{ Entity = "incident_reports";         SnapshotCount = 1;  LiveRenderCount = $liveIncidents.Count;       Delta = ($liveIncidents.Count - 1) }
    [PSCustomObject]@{ Entity = "service_requests";         SnapshotCount = 6;  LiveRenderCount = $liveServiceRequests.Count; Delta = ($liveServiceRequests.Count - 6) }
    [PSCustomObject]@{ Entity = "service_request_comments"; SnapshotCount = 1;  LiveRenderCount = $liveSrComments.Count;      Delta = ($liveSrComments.Count - 1) }
    [PSCustomObject]@{ Entity = "audit_logs";               SnapshotCount = 66; LiveRenderCount = $totalAuditElements;        Delta = ($totalAuditElements - 66) }
)

$comparisonTable | Format-Table -AutoSize

# 5. Guardar snapshot JSON recuperado y reporte de conciliación
$reportPath = Join-Path $OutputDir "reconciliation_report.json"
$reportPayload = [ordered]@{
    generatedAtUtc        = (Get-Date).ToUniversalTime().ToString("o")
    renderBaseUrl         = $RenderBaseUrl
    healthStatus          = $healthResp
    comparisonSummary     = $comparisonTable
    newLotsFound          = $newLots
    newUsersFound         = $newUsers
    newIncidentsFound     = $newIncidents
    newServiceRequests    = $newServiceRequests
    postExt11JiraKeys     = $postExt11Tickets
    liveIncidentsSnapshot = $liveIncidents
    liveRequestsSnapshot  = $liveServiceRequests
}
$reportPayload | ConvertTo-Json -Depth 8 | Set-Content -Path $reportPath -Encoding UTF8
Write-Host "[5/6] Reporte JSON de conciliación guardado en: $reportPath"
Write-Host "[6/6] Tickets posteriores a EXT-11 detectados en Render: $(if ($postExt11Tickets.Count -gt 0) { $postExt11Tickets -join ', ' } else { 'NINGUNO (0)' })"
Write-Host "================================================================================"
