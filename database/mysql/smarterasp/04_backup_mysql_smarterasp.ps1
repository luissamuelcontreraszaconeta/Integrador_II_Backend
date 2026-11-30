<#
.SYNOPSIS
    EXPORTRACE - Script Automatizado de Respaldo Lógico Completo MySQL 8 (SmarterASP.NET / Local) + Evidencias Físicas
    Archivo: database/mysql/smarterasp/04_backup_mysql_smarterasp.ps1

.DESCRIPTION
    Ejecuta un respaldo lógico completo y consistente de MySQL 8 mediante `mysqldump`
    (--single-transaction --routines --triggers --events --set-gtid-purged=OFF --default-character-set=utf8mb4),
    empaqueta también los archivos físicos fuera de MySQL (documentos PDF, evidencias fotográficas QA
    y adjuntos de incidencias/solicitudes), verifica código de salida, existencia, tamaño mínimo,
    calcula hash criptográfico SHA-256, aplica política de retención escalonada (RPO <= 1h:
    frecuentes cada 30 min por 24h, diarios por 7 días, semanales por 4 semanas) y emite alertas ante fallos.

    Manejo seguro de credenciales:
    - NUNCA recibe ni almacena contraseñas hardcodeadas en el script.
    - Lee la contraseña desde la variable de entorno temporal `MYSQL_PWD` o `DB_PASSWORD` en memoria.
#>

[CmdletBinding()]
param(
    [Parameter(Mandatory = $false)]
    [string]$MysqlHost = $(if ($env:MYSQL_HOST) { $env:MYSQL_HOST } else { "mysql5049.site4now.net" }),

    [Parameter(Mandatory = $false)]
    [int]$MysqlPort = $(if ($env:MYSQL_PORT) { [int]$env:MYSQL_PORT } else { 3306 }),

    [Parameter(Mandatory = $false)]
    [string]$MysqlDatabase = $(if ($env:MYSQL_DATABASE) { $env:MYSQL_DATABASE } else { "db_ad18ce_exportracebd" }),

    [Parameter(Mandatory = $false)]
    [string]$MysqlUser = $(if ($env:MYSQL_USER) { $env:MYSQL_USER } else { "ad18ce_exportracebd" }),

    [Parameter(Mandatory = $false)]
    [ValidateSet("VERIFY_IDENTITY", "VERIFY_CA", "REQUIRED")]
    [string]$SslMode = $(if ($env:MYSQL_SSL_MODE) { $env:MYSQL_SSL_MODE } else { "REQUIRED" }),

    [Parameter(Mandatory = $false)]
    [string]$SslCaPath = $(if ($env:MYSQL_SSL_CA) { $env:MYSQL_SSL_CA } else { "" }),

    [Parameter(Mandatory = $false)]
    [ValidateSet("FREQUENT", "DAILY", "WEEKLY")]
    [string]$BackupTier = "FREQUENT",

    [Parameter(Mandatory = $false)]
    [string]$BackupRootDir = "",

    [Parameter(Mandatory = $false)]
    [string]$UploadsSourceDir = "",

    [Parameter(Mandatory = $false)]
    [string]$DockerContainerName = $(if ($env:MYSQL_DOCKER_CONTAINER) { $env:MYSQL_DOCKER_CONTAINER } else { "" })
)

$ErrorActionPreference = "Stop"
if ([string]::IsNullOrWhiteSpace($BackupRootDir)) {
    $BackupRootDir = if ($env:EXPORTRACE_BACKUP_DIR) { $env:EXPORTRACE_BACKUP_DIR } else { Join-Path $PSScriptRoot "backups" }
}
if ([string]::IsNullOrWhiteSpace($UploadsSourceDir)) {
    $UploadsSourceDir = if ($env:FILE_UPLOAD_DIR) { $env:FILE_UPLOAD_DIR } else { Join-Path (Resolve-Path "$PSScriptRoot\..\..\..").Path "data\uploads" }
}

$startTime = Get-Date
$timestamp = $startTime.ToString("yyyyMMdd_HHmmss")

$tierDir = Join-Path $BackupRootDir $BackupTier.ToLower()
$logsDir = Join-Path $BackupRootDir "logs"
New-Item -ItemType Directory -Force -Path $tierDir | Out-Null
New-Item -ItemType Directory -Force -Path $logsDir | Out-Null

$logFile  = Join-Path $logsDir "mysql_backup_execution.log"
$dumpFile = Join-Path $tierDir "exportrace_mysql_${MysqlDatabase}_${BackupTier}_${timestamp}.sql"
$shaFile  = "${dumpFile}.sha256"
$filesZip = Join-Path $tierDir "exportrace_files_${BackupTier}_${timestamp}.zip"
$filesSha = "${filesZip}.sha256"

function Write-BackupLog {
    param([string]$Level, [string]$Message)
    $line = "[{0}] [{1}] {2}" -f (Get-Date -Format "yyyy-MM-dd HH:mm:ss"), $Level, $Message
    Add-Content -Path $logFile -Value $line -Encoding UTF8
    if ($Level -eq "ERROR") {
        Write-Error $line -ErrorAction Continue
    } else {
        Write-Host $line
    }
}

function Send-BackupFailureAlert {
    param([string]$Reason)
    Write-BackupLog -Level "ERROR" -Message "ALERTA CRÍTICA DE RESPALDO MYSQL EXPORTRACE: $Reason"
    if ($env:BACKUP_ALERT_WEBHOOK_URL) {
        try {
            $payload = @{
                system    = "ExporTrace MySQL SmarterASP.NET Backup"
                status    = "FAILED"
                database  = $MysqlDatabase
                tier      = $BackupTier
                timestamp = (Get-Date -Format "o")
                reason    = $Reason
            } | ConvertTo-Json -Compress
            Invoke-RestMethod -Uri $env:BACKUP_ALERT_WEBHOOK_URL -Method Post -Body $payload -ContentType "application/json" -TimeoutSec 10 | Out-Null
        } catch {
            Write-BackupLog -Level "WARN" -Message "No se pudo enviar alerta HTTP al webhook configurado: $($_.Exception.Message)"
        }
    }
}

try {
    Write-BackupLog -Level "INFO" -Message "Iniciando respaldo lógico completo MySQL 8 (Tier=$BackupTier, Host=$MysqlHost, Port=$MysqlPort, DB=$MysqlDatabase, SslMode=$SslMode)"

    if (-not $env:MYSQL_PWD -and $env:DB_PASSWORD) {
        $env:MYSQL_PWD = $env:DB_PASSWORD
    }
    if (-not $env:MYSQL_PWD) {
        throw "No se definió la variable de entorno temporal MYSQL_PWD ni DB_PASSWORD en la sesión actual."
    }

    $sslArgs = @("--ssl-mode=$SslMode")
    if (-not [string]::IsNullOrWhiteSpace($SslCaPath)) {
        $sslArgs += "--ssl-ca=$SslCaPath"
    }

    if (-not [string]::IsNullOrWhiteSpace($DockerContainerName)) {
        Write-BackupLog -Level "INFO" -Message "Ejecutando mysqldump mediante contenedor Docker '$DockerContainerName'..."
        $containerTmp = "/tmp/exportrace_mysql_${timestamp}.sql"
        $dumpCmd = "mysqldump -h $MysqlHost -P $MysqlPort -u $MysqlUser --single-transaction --routines --triggers --no-tablespaces --set-gtid-purged=OFF --default-character-set=utf8mb4 --ssl-mode=$SslMode $MysqlDatabase > $containerTmp"
        & docker exec -e MYSQL_PWD=$env:MYSQL_PWD $DockerContainerName sh -c $dumpCmd
        if ($LASTEXITCODE -ne 0) {
            throw "mysqldump dentro del contenedor Docker finalizó con código de error $LASTEXITCODE"
        }
        & docker cp "${DockerContainerName}:${containerTmp}" $dumpFile
        if ($LASTEXITCODE -ne 0) {
            throw "docker cp del archivo dump MySQL finalizó con código de error $LASTEXITCODE"
        }
        & docker exec $DockerContainerName rm -f $containerTmp | Out-Null
    } else {
        $mysqldumpCmd = Get-Command "mysqldump" -ErrorAction SilentlyContinue
        if (-not $mysqldumpCmd) {
            throw "No se encontró el binario 'mysqldump' en el PATH ni se especificó -DockerContainerName."
        }
        & mysqldump -h $MysqlHost -P $MysqlPort -u $MysqlUser --single-transaction --routines --triggers --no-tablespaces --set-gtid-purged=OFF --default-character-set=utf8mb4 @sslArgs --result-file=$dumpFile $MysqlDatabase
        if ($LASTEXITCODE -ne 0) {
            throw "mysqldump finalizó con código de salida no exitoso: $LASTEXITCODE"
        }
    }

    if (-not (Test-Path $dumpFile)) {
        throw "El archivo de respaldo '$dumpFile' no fue creado."
    }
    $dumpItem = Get-Item $dumpFile
    if ($dumpItem.Length -lt 1024) {
        throw "El archivo de respaldo '$dumpFile' tiene un tamaño sospechosamente pequeño ($($dumpItem.Length) bytes)."
    }

    # Calcular suma de verificación SHA-256
    $hashObj = Get-FileHash -Path $dumpFile -Algorithm SHA256
    $shaLine = "$($hashObj.Hash.ToLower())  $($dumpItem.Name)"
    Set-Content -Path $shaFile -Value $shaLine -Encoding ASCII

    # Respaldar archivos físicos fuera de MySQL
    $filesSize = 0
    $filesHash = "N/A"
    if (Test-Path $UploadsSourceDir) {
        $fileItems = Get-ChildItem -Path $UploadsSourceDir -Recurse -File -ErrorAction SilentlyContinue
        if ($fileItems -and $fileItems.Count -gt 0) {
            Compress-Archive -Path "$UploadsSourceDir\*" -DestinationPath $filesZip -CompressionLevel Optimal -Force
            $zipItem = Get-Item $filesZip
            $filesSize = $zipItem.Length
            $zipHashObj = Get-FileHash -Path $filesZip -Algorithm SHA256
            $filesHash = $zipHashObj.Hash.ToLower()
            Set-Content -Path $filesSha -Value "$filesHash  $($zipItem.Name)" -Encoding ASCII
            Write-BackupLog -Level "INFO" -Message "Archivos físicos empaquetados: $filesZip ($filesSize bytes, SHA256=$filesHash)"
        }
    }

    # Política de Retención (FREQUENT=24h, DAILY=7d, WEEKLY=28d)
    $retentionHours = switch ($BackupTier) {
        "FREQUENT" { 24 }
        "DAILY"    { 24 * 7 }
        "WEEKLY"   { 24 * 28 }
    }
    $cutoff = (Get-Date).AddHours(-$retentionHours)
    $expiredFiles = Get-ChildItem -Path $tierDir -File | Where-Object { $_.LastWriteTime -lt $cutoff }
    foreach ($old in $expiredFiles) {
        Remove-Item -Path $old.FullName -Force
        Write-BackupLog -Level "INFO" -Message "Retención aplicada ($BackupTier > ${retentionHours}h): eliminado $($old.Name)"
    }

    $durationSec = [math]::Round(((Get-Date) - $startTime).TotalSeconds, 2)
    Write-BackupLog -Level "INFO" -Message "RESPALDO MYSQL EXITOSO: File='$($dumpItem.Name)', Size=$($dumpItem.Length) bytes, SHA256=$($hashObj.Hash.ToLower()), Duration=${durationSec}s"

    [PSCustomObject]@{
        Status          = "SUCCESS"
        Database        = $MysqlDatabase
        BackupTier      = $BackupTier
        DumpFilePath    = $dumpFile
        DumpSizeBytes   = $dumpItem.Length
        Sha256          = $hashObj.Hash.ToLower()
        Sha256FilePath  = $shaFile
        FilesZipPath    = $(if (Test-Path $filesZip) { $filesZip } else { $null })
        FilesSizeBytes  = $filesSize
        FilesSha256     = $filesHash
        DurationSeconds = $durationSec
        Timestamp       = $startTime.ToString("o")
    }

} catch {
    Send-BackupFailureAlert -Reason $_.Exception.Message
    throw
}
