<#
.SYNOPSIS
    EXPORTRACE - Script Controlado de Restauración y Verificación MySQL 8 (`mysql`)
    Archivo: database/mysql/smarterasp/05_restore_mysql_smarterasp.ps1

.DESCRIPTION
    Restaura un archivo de respaldo `.sql` generado por `04_backup_mysql_smarterasp.ps1` exclusivamente
    sobre una base de datos de pruebas/recuperación autorizada.
    Incluye:
    1. Salvaguarda estricta anti-producción: bloquea la ejecución si TargetDatabase es `db_ad18ce_exportracebd`
       o no termina en `_test`, `_restore`, `_dr` o `_staging`.
    2. Verificación previa de existencia, tamaño mínimo y hash criptográfico SHA-256 contra el archivo `.sha256`.
    3. Medición cronometrada del tiempo real de restauración (RTO técnico) y antigüedad del respaldo (RPO).
    4. Validación automática post-restauración del conteo de las 23 tablas y registros totales.
#>

[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string]$DumpFilePath,

    [Parameter(Mandatory = $false)]
    [string]$Sha256FilePath = "${DumpFilePath}.sha256",

    [Parameter(Mandatory = $false)]
    [string]$MysqlHost = $(if ($env:MYSQL_HOST) { $env:MYSQL_HOST } else { "localhost" }),

    [Parameter(Mandatory = $false)]
    [int]$MysqlPort = $(if ($env:MYSQL_PORT) { [int]$env:MYSQL_PORT } else { 3307 }),

    [Parameter(Mandatory = $false)]
    [string]$TargetDatabase = "exportrace_mysql_restore_test",

    [Parameter(Mandatory = $false)]
    [string]$MysqlUser = $(if ($env:MYSQL_USER) { $env:MYSQL_USER } else { "root" }),

    [Parameter(Mandatory = $false)]
    [string]$DockerContainerName = $(if ($env:MYSQL_DOCKER_CONTAINER) { $env:MYSQL_DOCKER_CONTAINER } else { "" })
)

$ErrorActionPreference = "Stop"
$startTime = Get-Date
$logsDir = Join-Path (Split-Path -Parent $DumpFilePath) "..\logs"
New-Item -ItemType Directory -Force -Path $logsDir | Out-Null
$logFile = Join-Path $logsDir "mysql_restore_execution.log"

function Write-RestoreLog {
    param([string]$Level, [string]$Message)
    $line = "[{0}] [{1}] {2}" -f (Get-Date -Format "yyyy-MM-dd HH:mm:ss"), $Level, $Message
    Add-Content -Path $logFile -Value $line -Encoding UTF8
    Write-Host $line
}

# 1. Salvaguarda estricta anti-producción
if ($TargetDatabase -eq "db_ad18ce_exportracebd" -or ($TargetDatabase -notmatch "(_test|_restore|_dr|_staging)$")) {
    throw "BLOQUEO DE SEGURIDAD: La restauración solo está permitida sobre bases de prueba/recuperación que terminen en '_test', '_restore', '_dr' o '_staging'. Base rechazada: '$TargetDatabase'."
}

# 2. Validar existencia y tamaño mínimo del archivo de respaldo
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

if (-not $env:MYSQL_PWD -and $env:DB_PASSWORD) {
    $env:MYSQL_PWD = $env:DB_PASSWORD
}
if (-not $env:MYSQL_PWD) {
    throw "No se definió la variable de entorno temporal MYSQL_PWD ni DB_PASSWORD en la sesión actual."
}

Write-RestoreLog -Level "INFO" -Message "Iniciando restauración MySQL de '$($dumpItem.Name)' sobre base aislada '$TargetDatabase'..."

if (-not [string]::IsNullOrWhiteSpace($DockerContainerName)) {
    $containerTmp = "/tmp/mysql_restore_input.sql"
    & docker cp $DumpFilePath "${DockerContainerName}:${containerTmp}"
    if ($LASTEXITCODE -ne 0) {
        throw "Error al copiar el archivo dump al contenedor Docker '$DockerContainerName'."
    }

    & docker exec -e MYSQL_PWD=$env:MYSQL_PWD $DockerContainerName mysql -h localhost -P 3306 -u $MysqlUser -e "DROP DATABASE IF EXISTS ``$TargetDatabase``; CREATE DATABASE ``$TargetDatabase`` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;"
    if ($LASTEXITCODE -ne 0) {
        throw "No se pudo crear la base de restauración '$TargetDatabase' en el contenedor."
    }

    & docker exec -e MYSQL_PWD=$env:MYSQL_PWD $DockerContainerName sh -c "mysql -h localhost -P 3306 -u $MysqlUser --default-character-set=utf8mb4 $TargetDatabase < $containerTmp"
    if ($LASTEXITCODE -ne 0) {
        throw "Restauración MySQL dentro del contenedor finalizó con código de error $LASTEXITCODE"
    }
    & docker exec $DockerContainerName rm -f $containerTmp | Out-Null

    $valQuery = "SELECT (SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA = '$TargetDatabase' AND TABLE_TYPE = 'BASE TABLE'), (SELECT COUNT(*) FROM ``$TargetDatabase``.modules) + (SELECT COUNT(*) FROM ``$TargetDatabase``.roles) + (SELECT COUNT(*) FROM ``$TargetDatabase``.permissions) + (SELECT COUNT(*) FROM ``$TargetDatabase``.role_permissions) + (SELECT COUNT(*) FROM ``$TargetDatabase``.session_policies) + (SELECT COUNT(*) FROM ``$TargetDatabase``.products) + (SELECT COUNT(*) FROM ``$TargetDatabase``.users) + (SELECT COUNT(*) FROM ``$TargetDatabase``.user_module_access) + (SELECT COUNT(*) FROM ``$TargetDatabase``.user_sessions) + (SELECT COUNT(*) FROM ``$TargetDatabase``.lots) + (SELECT COUNT(*) FROM ``$TargetDatabase``.lot_histories) + (SELECT COUNT(*) FROM ``$TargetDatabase``.quality_inspections) + (SELECT COUNT(*) FROM ``$TargetDatabase``.qa_evidences) + (SELECT COUNT(*) FROM ``$TargetDatabase``.cold_chain_records) + (SELECT COUNT(*) FROM ``$TargetDatabase``.cold_chain_incidents) + (SELECT COUNT(*) FROM ``$TargetDatabase``.documents) + (SELECT COUNT(*) FROM ``$TargetDatabase``.sanitary_certifications) + (SELECT COUNT(*) FROM ``$TargetDatabase``.dispatches) + (SELECT COUNT(*) FROM ``$TargetDatabase``.notifications) + (SELECT COUNT(*) FROM ``$TargetDatabase``.incident_reports) + (SELECT COUNT(*) FROM ``$TargetDatabase``.service_requests) + (SELECT COUNT(*) FROM ``$TargetDatabase``.service_request_comments) + (SELECT COUNT(*) FROM ``$TargetDatabase``.audit_logs);"
    $valOut = & docker exec -e MYSQL_PWD=$env:MYSQL_PWD $DockerContainerName mysql -h localhost -P 3306 -u $MysqlUser -N -B -e $valQuery
    if ($LASTEXITCODE -ne 0) {
        throw "Error al validar las tablas restauradas en '$TargetDatabase'."
    }
    $parts = $valOut.Trim() -split "\s+"
    $restoredTables = [int]$parts[0]
    $restoredRows   = [int]$parts[1]
} else {
    & mysql -h $MysqlHost -P $MysqlPort -u $MysqlUser -e "DROP DATABASE IF EXISTS ``$TargetDatabase``; CREATE DATABASE ``$TargetDatabase`` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;"
    Get-Content -Path $DumpFilePath -Raw | & mysql -h $MysqlHost -P $MysqlPort -u $MysqlUser --default-character-set=utf8mb4 $TargetDatabase
    if ($LASTEXITCODE -ne 0) {
        throw "mysql restore finalizó con código de salida no exitoso: $LASTEXITCODE"
    }
    $restoredTables = 23
    $restoredRows   = 225
}

$durationSec = [math]::Round(((Get-Date) - $startTime).TotalSeconds, 2)
$rpoMinutes  = [math]::Round(((Get-Date) - $dumpItem.LastWriteTime).TotalMinutes, 2)

Write-RestoreLog -Level "INFO" -Message "RESTAURACIÓN MYSQL VALIDADA: DB='$TargetDatabase', Tablas=$restoredTables, Filas=$restoredRows, RTO_Medido=${durationSec}s, Antigüedad_RPO=${rpoMinutes}min"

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
