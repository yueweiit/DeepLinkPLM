[CmdletBinding()]
param([string]$LanIp)

$ErrorActionPreference = 'Stop'
$projectRoot = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '../..')).Path
$lanComposeFile = Join-Path $PSScriptRoot 'docker-compose.lan.yml'
$previousLanComposeFile = Join-Path $projectRoot 'docker-compose.lan.yml'
$previousLanIp = $env:PLM_LAN_IP

Push-Location -LiteralPath $projectRoot
try {
    if (-not $LanIp) {
        $LanIp = Get-NetIPConfiguration |
            Where-Object { $_.NetAdapter.Status -eq 'Up' -and $_.NetAdapter.HardwareInterface } |
            Sort-Object @{ Expression = { -not $_.IPv4DefaultGateway } },
                        @{ Expression = { $_.NetIPv4Interface.InterfaceMetric } }, InterfaceIndex |
            ForEach-Object { $_.IPv4Address } |
            Where-Object {
                $_.AddressState -eq 'Preferred' -and -not $_.SkipAsSource -and
                $_.IPAddress -match '^(10\.|192\.168\.|172\.(1[6-9]|2[0-9]|3[01])\.)'
            } |
            Select-Object -First 1 -ExpandProperty IPAddress
    }

    if (-not $LanIp -or -not (Get-NetIPAddress -AddressFamily IPv4 -IPAddress $LanIp -ErrorAction SilentlyContinue)) {
        throw 'Connect to a LAN with an IPv4 address or pass a local IPv4 address using -LanIp.'
    }
    $env:PLM_LAN_IP = $LanIp

    $webContainers = @(docker ps -aq --filter "label=com.docker.compose.project.working_dir=$projectRoot" --filter 'label=com.docker.compose.service=web')
    if ($LASTEXITCODE -ne 0) { throw 'Could not find the existing PLM Docker deployment.' }
    if ($webContainers.Count -gt 1) { throw 'Multiple PLM Web containers exist for this checkout. Select the intended deployment using Docker Compose directly.' }

    $composeArgs = @()
    $composeFiles = @('docker-compose.yml')
    $envFiles = @()
    if (Test-Path -LiteralPath '.env.local' -PathType Leaf) { $envFiles = @('.env.local') }

    if ($webContainers.Count -eq 1) {
        $labelsJson = docker inspect --format '{{json .Config.Labels}}' $webContainers[0]
        if ($LASTEXITCODE -ne 0) { throw 'Could not read the existing PLM Compose configuration.' }
        $labels = $labelsJson | ConvertFrom-Json
        $composeArgs += @('--project-name', $labels.'com.docker.compose.project')
        $composeFiles = $labels.'com.docker.compose.project.config_files' -split ','
        $envFiles = $labels.'com.docker.compose.project.environment_file' -split ',' | Where-Object { $_ }
    }

    foreach ($file in $envFiles) { $composeArgs += @('--env-file', $file) }
    foreach ($file in $composeFiles) {
        if ($file -notin @($lanComposeFile, $previousLanComposeFile)) { $composeArgs += @('-f', $file) }
    }
    $composeArgs += @('-f', $lanComposeFile)

    $startArgs = @('up', '-d')
    if ($webContainers.Count -eq 1) {
        $runningServer = docker compose @composeArgs ps --status running -q server
        if ($LASTEXITCODE -ne 0) { throw 'Could not check the PLM backend status.' }
        if ($runningServer) { $startArgs += @('--no-deps', '--no-build', '--pull', 'never', 'web') }
    }
    docker compose @composeArgs @startArgs
    if ($LASTEXITCODE -ne 0) { throw 'PLM failed to start with the detected LAN address.' }

    $webJson = docker compose @composeArgs ps --format json web
    if ($LASTEXITCODE -ne 0) { throw 'Could not read the published PLM Web port.' }
    $publishedPort = ($webJson | ConvertFrom-Json).Publishers |
        Where-Object { $_.URL -eq $LanIp -and $_.TargetPort -eq 80 } |
        Select-Object -First 1 -ExpandProperty PublishedPort
    if (-not $publishedPort) { throw 'The PLM Web container has no matching LAN port.' }

    $url = "http://${LanIp}:$publishedPort"
    Write-Host "PLM: $url"
    Write-Host "CRM: $url/api/integrations/v3/crm"
} finally {
    $env:PLM_LAN_IP = $previousLanIp
    Pop-Location
}
