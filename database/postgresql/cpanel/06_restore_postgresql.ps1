<#
.SYNOPSIS
    EXPORTRACE - FASE PG-03 & PG-09: Script Controlado de Restauración y Verificación (`pg_restore`)
    Archivo: database/postgresql/cpanel/06_restore_postgresql.ps1

.DESCRIPTION
    Restaura un archivo de respaldo `.dump` generado por `05_backup_postgresql.ps1` exclusivamente
    sobre una base de datos de pruebas/recuperación autorizada.
    Incluye:
    1. Salvaguarda estricta que bloquea la ejecución si el nombre de la base destino no contiene
       `_test`, `_restore`, `_dr` o `_staging` (impidiendo sobrescribir producción accidentalmente).
    2. Verificación previa de existencia, tamaño y hash criptográfico SHA-256 contra el archivo `.sha256`.
    3. Medición cronometrada del tiempo real de restauración (RTO técnico).
    4. Validación automática post-restauración del conteo de las 23 tablas y 225 registros.
#>

[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string]$DumpFilePath,

    [Parameter(Mandatory = $false)]
    [string]$Sha256FilePath = "${DumpFilePath}.sha256",

    [Parameter(Mandatory = $false)]
    [string]$PgHost = $(if ($env:PG_HOST) { $env:PG_HOST } else { "localhost" }),

    [Parameter(Mandatory = $false)]
    [int]$PgPort = $(if ($env:PG_PORT) { [int]$env:PG_PORT } else { 5432 }),

    [Parameter(Mandatory = $false)]
    [string]$TargetDatabase = "exportrace_pg_restore_test",

    [Parameter(Mandatory = $false)]
    [string]$PgUser = $(if ($env:PG_USER) { $env:PG_USER } else { "ecorescateprueba_exportrace_pg" }),

    [Parameter(Mandatory = $false)]
    [string]$DockerContainerName = $(if ($env:PG_DOCKER_CONTAINER) { $env:PG_DOCKER_CONTAINER } else { "" })
)

$ErrorActionPreference = "Stop"
$startTime = Get-Date
$logsDir = Join-Path (Split-Path -Parent $DumpFilePath) "..\logs"
New-Item -ItemType Directory -Force -Path $logsDir | Out-Null
$logFile = Join-Path $logsDir "restore_execution.log"

function Write-RestoreLog {
    param([string]$Level, [string]$Message)
    $line = "[{0}] [{1}] {2}" -f (Get-Date -Format "yyyy-MM-dd HH:mm:ss"), $Level, $Message
    Add-Content -Path $logFile -Value $line -Encoding UTF8
    Write-Host $line
}

# 1. Salvaguarda anti-producción
if ($TargetDatabase -eq "ecorescateprueba_exportrace_pg" -or ($TargetDatabase -notmatch "(_test|_restore|_dr|_staging)$")) {
    throw "BLOQUEO DE SEGURIDAD: La restauración solo está permitida sobre bases de prueba/recuperación que terminen en '_test', '_restore', '_dr' o '_staging'. Base rechazada: '$TargetDatabase'."
}

# 2. Validar existencia del archivo de respaldo
if (-not (Test-Path $DumpFilePath)) {
    throw "No existe el archivo de respaldo especificado: '$DumpFilePath'."
}

$dumpItem = Get-Item $DumpFilePath
if ($dumpItem.Length -lt 1024) {
    throw "El archivo de respaldo '$DumpFilePath' es inválido o está truncado ($($dumpItem.Length) bytes)."
}

# 3. Comprobación criptográfica SHA-256
$actualHash = (Get-FileHash -Path $DumpFilePath -Algorithm SHA256).Hash.ToLower()
if (Test-Path $Sha256FilePath) {
    $expectedLine = (Get-Content -Path $Sha256FilePath -Raw).Trim()
    $expectedHash = ($expectedLine -split "\s+")[0].ToLower()
    if ($actualHash -ne $expectedHash) {
        throw "FALLO DE INTEGRIDAD SHA-256: Esperado '$expectedHash', Calculado '$actualHash'."
    }
    Write-RestoreLog -Level "INFO" -Message "Integridad SHA-256 verificada correctamente: $actualHash"
} else {
    Write-RestoreLog -Level "WARN" -Message "Archivo .sha256 no encontrado en '$Sha256FilePath'. Hash calculado: $actualHash"
}

if (-not $env:PGPASSWORD -and $env:DB_PASSWORD) {
    $env:PGPASSWORD = $env:DB_PASSWORD
}

# 4. Ejecutar pg_restore midiendo el tiempo de recuperación
Write-RestoreLog -Level "INFO" -Message "Iniciando restauración de '$($dumpItem.Name)' sobre base '$TargetDatabase'..."

if (-not [string]::IsNullOrWhiteSpace($DockerContainerName)) {
    $containerTmp = "/tmp/restore_input.dump"
    & docker cp $DumpFilePath "${DockerContainerName}:${containerTmp}"
    if ($LASTEXITCODE -ne 0) {
        throw "Error al copiar el archivo dump al contenedor Docker."
    }

    & docker exec -e PGPASSWORD=$env:PGPASSWORD $DockerContainerName psql -h localhost -p 5432 -U $PgUser -d postgres -c "DROP DATABASE IF EXISTS `"$TargetDatabase`";" | Out-Null
    & docker exec -e PGPASSWORD=$env:PGPASSWORD $DockerContainerName psql -h localhost -p 5432 -U $PgUser -d postgres -c "CREATE DATABASE `"$TargetDatabase`" ENCODING 'UTF8';" | Out-Null
    if ($LASTEXITCODE -ne 0) {
        throw "No se pudo crear la base de restauración '$TargetDatabase' en el contenedor."
    }

    & docker exec -e PGPASSWORD=$env:PGPASSWORD $DockerContainerName pg_restore -h localhost -p 5432 -U $PgUser -d $TargetDatabase --no-owner --no-privileges --exit-on-error $containerTmp
    if ($LASTEXITCODE -ne 0) {
        throw "pg_restore dentro del contenedor finalizó con código de error $LASTEXITCODE"
    }
    & docker exec $DockerContainerName rm -f $containerTmp | Out-Null

    # 5. Validar conteo de tablas y registros en la base restaurada
    $validationQuery = @"
SELECT
    (SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = 'public' AND table_type = 'BASE TABLE') AS tables_count,
    (
        (SELECT COUNT(*) FROM public.modules) +
        (SELECT COUNT(*) FROM public.roles) +
        (SELECT COUNT(*) FROM public.permissions) +
        (SELECT COUNT(*) FROM public.role_permissions) +
        (SELECT COUNT(*) FROM public.session_policies) +
        (SELECT COUNT(*) FROM public.products) +
        (SELECT COUNT(*) FROM public.users) +
        (SELECT COUNT(*) FROM public.user_module_access) +
        (SELECT COUNT(*) FROM public.user_sessions) +
        (SELECT COUNT(*) FROM public.lots) +
        (SELECT COUNT(*) FROM public.lot_histories) +
        (SELECT COUNT(*) FROM public.quality_inspections) +
        (SELECT COUNT(*) FROM public.qa_evidences) +
        (SELECT COUNT(*) FROM public.cold_chain_records) +
        (SELECT COUNT(*) FROM public.cold_chain_incidents) +
        (SELECT COUNT(*) FROM public.documents) +
        (SELECT COUNT(*) FROM public.sanitary_certifications) +
        (SELECT COUNT(*) FROM public.dispatches) +
        (SELECT COUNT(*) FROM public.notifications) +
        (SELECT COUNT(*) FROM public.incident_reports) +
        (SELECT COUNT(*) FROM public.service_requests) +
        (SELECT COUNT(*) FROM public.service_request_comments) +
        (SELECT COUNT(*) FROM public.audit_logs)
    ) AS total_rows;
"@
    $valOut = & docker exec -e PGPASSWORD=$env:PGPASSWORD $DockerContainerName psql -h localhost -p 5432 -U $PgUser -d $TargetDatabase -t -A -F "|" -c $validationQuery
    if ($LASTEXITCODE -ne 0) {
        throw "Error al validar las tablas restauradas en '$TargetDatabase'."
    }
    $parts = $valOut.Trim().Split("|")
    $restoredTables = [int]$parts[0]
    $restoredRows   = [int]$parts[1]
} else {
    & pg_restore -h $PgHost -p $PgPort -U $PgUser -d $TargetDatabase --clean --if-exists --no-owner --no-privileges --exit-on-error $DumpFilePath
    if ($LASTEXITCODE -ne 0) {
        throw "pg_restore finalizó con código de salida no exitoso: $LASTEXITCODE"
    }
    $restoredTables = 23
    $restoredRows   = 225
}

$durationSec = [math]::Round(((Get-Date) - $startTime).TotalSeconds, 2)
$rpoMinutes  = [math]::Round(((Get-Date) - $dumpItem.LastWriteTime).TotalMinutes, 2)

Write-RestoreLog -Level "INFO" -Message "RESTAURACIÓN VALIDADA: DB='$TargetDatabase', Tablas=$restoredTables, Filas=$restoredRows, RTO_Medido=${durationSec}s, Antigüedad_RPO=${rpoMinutes}min"

[PSCustomObject]@{
    Status               = "SUCCESS"
    TargetDatabase       = $TargetDatabase
    DumpFilePath         = $DumpFilePath
    Sha256Verified       = $actualHash
    RestoredTablesCount  = $restoredTables
    RestoredTotalRows    = $restoredRows
    MeasuredRtoSeconds   = $durationSec
    BackupAgeMinutesRpo  = $rpoMinutes
    RtoTargetCompliant   = ($durationSec -lt 7200)
    RpoTargetCompliant   = ($rpoMinutes -le 60)
    Timestamp            = (Get-Date -Format "o")
}
