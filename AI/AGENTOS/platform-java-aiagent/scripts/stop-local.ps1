# Stops the containers. Data volumes are kept; nothing is deleted.
. "$PSScriptRoot\_common.ps1"
docker compose --profile testing --profile observability --profile streaming --profile langfuse stop
Write-Host "Stopped. Volumes are preserved. Start again with .\scripts\start-local.ps1"
