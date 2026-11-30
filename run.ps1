# Uso: .\run.ps1 <comando> [opciones]
# Usa JDK 21 solo en este proceso; no cambia Java 8 ni PATH. (Archivo en ASCII para PowerShell 5.1.)
$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$jdk = Get-ChildItem 'C:\Program Files\Eclipse Adoptium' -Directory -Filter 'jdk-21*' -ErrorAction SilentlyContinue |
    Sort-Object Name -Descending | Select-Object -First 1
if (-not $jdk) { Write-Host 'No se encontro Temurin JDK 21.'; exit 1 }
$env:JAVA_HOME = $jdk.FullName
[Console]::OutputEncoding = [Text.Encoding]::UTF8

# La tarea diaria usa tu usuario, sin permisos de administrador.
$taskName = 'LigaMX-Predictor-Update'
if ($args.Count -gt 0 -and $args[0] -eq 'install-task') {
    $argument = '-NoProfile -NonInteractive -WindowStyle Hidden -ExecutionPolicy Bypass -File "{0}" scheduled-update' -f (Join-Path $root 'run.ps1')
    $action = New-ScheduledTaskAction -Execute "$env:SystemRoot\System32\WindowsPowerShell\v1.0\powershell.exe" -Argument $argument -WorkingDirectory $root
    $trigger = New-ScheduledTaskTrigger -Daily -At '09:00'
    $settings = New-ScheduledTaskSettingsSet -StartWhenAvailable -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries `
        -MultipleInstances IgnoreNew -ExecutionTimeLimit (New-TimeSpan -Hours 1)
    $principal = New-ScheduledTaskPrincipal -UserId "$env:USERDOMAIN\$env:USERNAME" -LogonType Interactive -RunLevel Limited
    Register-ScheduledTask -TaskName $taskName -Action $action -Trigger $trigger -Settings $settings -Principal $principal `
        -Description 'Actualiza una vez al dia los datos de Predictor Liga MX.' -Force | Out-Null
    Write-Host "Tarea creada: $taskName (todos los dias a las 09:00, hora de esta PC)."
    exit 0
}
if ($args.Count -gt 0 -and $args[0] -eq 'uninstall-task') {
    if (Get-ScheduledTask -TaskName $taskName -ErrorAction SilentlyContinue) {
        Unregister-ScheduledTask -TaskName $taskName -Confirm:$false
        Write-Host "Tarea eliminada: $taskName."
    } else {
        Write-Host 'La tarea no existe.'
    }
    exit 0
}

# La tarea guarda su salida en logs/scheduled-update.log (solo la ultima ejecucion).
$commandArgs = @($args)
$log = $null
if ($commandArgs.Count -gt 0 -and $commandArgs[0] -eq 'scheduled-update') {
    $commandArgs = @('update')
    $logDir = Join-Path $root 'logs'
    if (-not (Test-Path -LiteralPath $logDir)) { New-Item -ItemType Directory -Path $logDir | Out-Null }
    $log = Join-Path $logDir 'scheduled-update.log'
}

$code = 1
Push-Location -LiteralPath $root
try {
    $jar = Join-Path $root 'target\liga-mx-predictor-1.0.0.jar'
    $sources = @(Get-ChildItem -LiteralPath (Join-Path $root 'src\main') -Recurse -File) +
        @(Get-Item -LiteralPath (Join-Path $root 'pom.xml'))
    $newest = ($sources | Sort-Object LastWriteTime -Descending | Select-Object -First 1).LastWriteTime
    $build = -not (Test-Path -LiteralPath $jar)
    if (-not $build) { $build = (Get-Item -LiteralPath $jar).LastWriteTime -lt $newest }
    $code = 0
    if ($build) {
        Write-Host 'Compilando...'
        & (Join-Path $root 'mvnw.cmd') -B -q -DskipTests package
        $code = $LASTEXITCODE
    }
    if ($code -eq 0) {
        # Java puede escribir avisos en stderr; no deben detener el script.
        $ErrorActionPreference = 'Continue'
        $java = @('-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8', "-Dligamx.home=$root",
            '-cp', "$jar;$root\target\lib\*", 'mx.ligamx.predictor.cli.Main') + $commandArgs
        if ($log) {
            "Inicio: $(Get-Date -Format s)" | Out-File -LiteralPath $log -Encoding utf8
            & "$env:JAVA_HOME\bin\java.exe" @java | Out-File -LiteralPath $log -Encoding utf8 -Append
            $code = $LASTEXITCODE
            "Fin: $(Get-Date -Format s), codigo $code" | Out-File -LiteralPath $log -Encoding utf8 -Append
        } else {
            & "$env:JAVA_HOME\bin\java.exe" @java
            $code = $LASTEXITCODE
        }
    }
} finally {
    Pop-Location
}
exit $code
