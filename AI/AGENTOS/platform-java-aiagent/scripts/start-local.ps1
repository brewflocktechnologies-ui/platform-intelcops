# Builds and starts the local stack, then waits until every service is healthy.
. "$PSScriptRoot\_common.ps1"
$envMap = Read-DotEnv
$profileArgs = Get-ComposeProfileArgs $envMap
if ($envMap['LITELLM_CONFIG'] -ne 'config.mock.yaml' -and -not $envMap['ANTHROPIC_API_KEY']) {
    Write-Warning "ANTHROPIC_API_KEY is empty: investigations will fail at the model call. Set it in .env, or set LITELLM_CONFIG=config.mock.yaml for the offline mock model."
}
docker compose @profileArgs config -q
docker compose @profileArgs up --build -d
$deadline = (Get-Date).AddMinutes(5)
while ($true) {
    $states = docker compose @profileArgs ps --format '{{.Service}}={{.Health}}'
    $pending = @($states | Where-Object { $_ -notmatch '=(healthy)?$' })
    if ($pending.Count -eq 0) { break }
    if ((Get-Date) -gt $deadline) { docker compose @profileArgs ps; throw "Not healthy after 5 minutes: $($pending -join ', ')" }
    Start-Sleep -Seconds 3
}
docker compose @profileArgs ps
$base = Get-ApiBase $envMap
Write-Host ""
Write-Host "Dashboard:    $base/            (users: operator / admin, passwords in .env)"
Write-Host "API docs:     $base/swagger-ui.html"
Write-Host "Temporal UI:  http://localhost:$(if ($envMap['TEMPORAL_UI_PORT']) { $envMap['TEMPORAL_UI_PORT'] } else { '8233' })"
if ($envMap['OTEL_COLLECTOR_CONFIG'] -eq 'otel-collector.langfuse.yaml') { Write-Host "Langfuse:     http://localhost:$(if ($envMap['LANGFUSE_PORT']) { $envMap['LANGFUSE_PORT'] } else { '3000' })   (LANGFUSE_INIT_USER_EMAIL / _PASSWORD in .env)" }
if ($envMap['STREAMING_ENABLED'] -eq 'true') { Write-Host "Kafka:        localhost:$(if ($envMap['KAFKA_PORT']) { $envMap['KAFKA_PORT'] } else { '9094' })   topic txn.exception-events   (.\scripts\send-stream-event.ps1)" }
Write-Host "Next:         .\scripts\verify-local.ps1"
