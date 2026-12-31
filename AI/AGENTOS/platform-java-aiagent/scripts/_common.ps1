# Shared helpers for the local scripts (Windows PowerShell 5.1 and PowerShell 7).
$ErrorActionPreference = 'Stop'
$script:Root = Split-Path -Parent $PSScriptRoot
Set-Location $script:Root

function Read-DotEnv {
    if (-not (Test-Path "$script:Root\.env")) { throw ".env not found. Run: Copy-Item .env.example .env   and fill it in." }
    $map = @{}
    foreach ($line in Get-Content "$script:Root\.env") {
        if ($line -match '^\s*([A-Z0-9_]+)=(.*)$') { $map[$Matches[1]] = $Matches[2].Trim() }
    }
    return $map
}

function Get-ComposeProfileArgs($envMap) {
    # The mock model container is only needed when LiteLLM is pointed at it.
    $p = @()
    if ($envMap['LITELLM_CONFIG'] -eq 'config.mock.yaml') { $p += @('--profile', 'testing') }
    if ($envMap['STREAMING_ENABLED'] -eq 'true') { $p += @('--profile', 'streaming') }
    if ($envMap['OTEL_COLLECTOR_CONFIG'] -eq 'otel-collector.langfuse.yaml') { $p += @('--profile', 'langfuse') }
    return $p
}

function New-ApiHeaders($user, $password) {
    $token = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes("${user}:${password}"))
    return @{ Authorization = "Basic $token"; 'X-Requested-With' = 'txn-scripts' }
}

function Get-ApiBase($envMap) {
    $port = $envMap['API_PORT']; if (-not $port) { $port = '8080' }
    return "http://localhost:$port"
}

function Wait-Investigation($base, $headers, $id, $timeoutSeconds = 240) {
    $deadline = (Get-Date).AddSeconds($timeoutSeconds)
    while ($true) {
        $inv = Invoke-RestMethod -Uri "$base/api/v1/investigations/$id" -Headers $headers
        if (@('COMPLETED', 'FAILED', 'REFUSED', 'CANCELLED', 'REJECTED') -contains $inv.status -and $inv.report) { return $inv }
        if ((Get-Date) -gt $deadline) { throw "Investigation $id did not finish within $timeoutSeconds s (status $($inv.status))" }
        Start-Sleep -Milliseconds 700
    }
}
