<#
.SYNOPSIS
    EXPORTRACE - FASE PG-03 & PG-09: Script Automatizado de Respaldo Lógico Completo PostgreSQL + Evidencias Físicas
    Archivo: database/postgresql/cpanel/05_backup_postgresql.ps1

.DESCRIPTION
    Ejecuta un respaldo lógico completo consistente de PostgreSQL mediante `pg_dump` (formato custom `-Fc`
    comprimido, compatible con `pg_restore`), empaqueta también los archivos físicos fuera de PostgreSQL
    (documentos PDF, evidencias fotográficas QA y adjuntos de incidencias/solicitudes), verifica código
    de salida, existencia, tamaño mínimo, calcula hash criptográfico SHA-256, aplica política de retención
    (frecuentes cada 30 min por 24h, diarios por 7 días, semanales por 4 semanas) y emite alertas ante fallos.

    Manejo seguro de credenciales:
    - NUNCA recibe ni almacena contraseñas hardcodeadas en el script.
    - Lee la contraseña desde la variable de entorno `PGPASSWORD` o `DB_PASSWORD`, o utiliza `~/.pgpass` / `%APPDATA%\postgresql\pgpass.conf`.
#>

[CmdletBinding()]
param(
    [Parameter(Mandatory = $false)]
    [string]$PgHost = $(if ($env:PG_HOST) { $env:PG_HOST } else { "localhost" }),

    [Parameter(Mandatory = $false)]
    [int]$PgPort = $(if ($env:PG_PORT) { [int]$env:PG_PORT } else { 5432 }),

    [Parameter(Mandatory = $false)]
    [string]$PgDatabase = $(if ($env:PG_DATABASE) { $env:PG_DATABASE } else { "ecorescateprueba_exportrace_pg" }),

    [Parameter(Mandatory = $false)]
    [string]$PgUser = $(if ($env:PG_USER) { $env:PG_USER } else { "ecorescateprueba_exportrace_pg" }),

    [Parameter(Mandatory = $false)]
    [ValidateSet("FREQUENT", "DAILY", "WEEKLY")]
    [string]$BackupTier = "FREQUENT",

    [Parameter(Mandatory = $false)]
    [string]$BackupRootDir = "",

    [Parameter(Mandatory = $false)]
    [string]$UploadsSourceDir = "",

    [Parameter(Mandatory = $false)]
    [string]$DockerContainerName = $(if ($env:PG_DOCKER_CONTAINER) { $env:PG_DOCKER_CONTAINER } else { "" })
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

# Directorios por nivel de retención (RPO = 1h -> respaldos cada 30 min)
$tierDir = Join-Path $BackupRootDir $BackupTier.ToLower()
$logsDir = Join-Path $BackupRootDir "logs"
New-Item -ItemType Directory -Force -Path $tierDir | Out-Null
New-Item -ItemType Directory -Force -Path $logsDir | Out-Null

$logFile = Join-Path $logsDir "backup_execution.log"
$dumpFile = Join-Path $tierDir "exportrace_pg_${PgDatabase}_${BackupTier}_${timestamp}.dump"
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
    Write-BackupLog -Level "ERROR" -Message "ALERTA CRÍTICA DE RESPALDO EXPORTRACE: $Reason"
    if ($env:BACKUP_ALERT_WEBHOOK_URL) {
        try {
            $payload = @{
                system    = "ExporTrace PostgreSQL Backup"
                status    = "FAILED"
                database  = $PgDatabase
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
    Write-BackupLog -Level "INFO" -Message "Iniciando respaldo lógico completo PostgreSQL (Tier=$BackupTier, Host=$PgHost, Port=$PgPort, DB=$PgDatabase)"

    # Configurar PGPASSWORD en sesión si se proveyó vía DB_PASSWORD
    if (-not $env:PGPASSWORD -and $env:DB_PASSWORD) {
        $env:PGPASSWORD = $env:DB_PASSWORD
    }

    # 1. Ejecutar pg_dump (nativo o vía contenedor Docker si DockerContainerName está definido)
    if (-not [string]::IsNullOrWhiteSpace($DockerContainerName)) {
        Write-BackupLog -Level "INFO" -Message "Ejecutando pg_dump mediante contenedor Docker '$DockerContainerName'..."
        $containerTmp = "/tmp/exportrace_pg_${timestamp}.dump"
        & docker exec -e PGPASSWORD=$env:PGPASSWORD $DockerContainerName pg_dump -h localhost -p 5432 -U $PgUser -d $PgDatabase -Fc -Z 6 --no-owner --no-privileges -f $containerTmp
        if ($LASTEXITCODE -ne 0) {
            throw "pg_dump dentro del contenedor Docker finalizó con código de error $LASTEXITCODE"
        }
        & docker cp "${DockerContainerName}:${containerTmp}" $dumpFile
        if ($LASTEXITCODE -ne 0) {
            throw "docker cp del archivo dump finalizó con código de error $LASTEXITCODE"
        }
        & docker exec $DockerContainerName rm -f $containerTmp | Out-Null
    } else {
        $pgDumpCmd = Get-Command "pg_dump" -ErrorAction SilentlyContinue
        if (-not $pgDumpCmd) {
            throw "No se encontró el binario 'pg_dump' en el PATH ni se especificó -DockerContainerName."
        }
        & pg_dump -h $PgHost -p $PgPort -U $PgUser -d $PgDatabase -Fc -Z 6 --no-owner --no-privileges -f $dumpFile
        if ($LASTEXITCODE -ne 0) {
            throw "pg_dump finalizó con código de salida no exitoso: $LASTEXITCODE"
        }
    }

    # 2. Validar existencia y tamaño mínimo del respaldo
    if (-not (Test-Path $dumpFile)) {
        throw "El archivo de respaldo '$dumpFile' no fue creado."
    }
    $dumpItem = Get-Item $dumpFile
    if ($dumpItem.Length -lt 1024) {
        throw "El archivo de respaldo '$dumpFile' tiene un tamaño sospechosamente pequeño ($($dumpItem.Length) bytes)."
    }

    # 3. Calcular y persistir suma de verificación SHA-256
    $hashObj = Get-FileHash -Path $dumpFile -Algorithm SHA256
    $shaLine = "$($hashObj.Hash.ToLower())  $($dumpItem.Name)"
    Set-Content -Path $shaFile -Value $shaLine -Encoding ASCII

    # 4. Respaldar archivos físicos fuera de PostgreSQL (PDFs, evidencias QA, adjuntos de incidentes/solicitudes)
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

    # 5. Aplicar Política de Retención (Fase PG-09: FREQUENT=24h, DAILY=7d, WEEKLY=28d)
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
    Write-BackupLog -Level "INFO" -Message "RESPALDO EXITOSO: File='$($dumpItem.Name)', Size=$($dumpItem.Length) bytes, SHA256=$($hashObj.Hash.ToLower()), Duration=${durationSec}s"

    # Retornar objeto estructurado para automatización y pruebas PG-24
    [PSCustomObject]@{
        Status          = "SUCCESS"
        Database        = $PgDatabase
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
