# Publishes one exception event to Kafka topic txn.exception-events (compose profile "streaming").
#   .\scripts\send-stream-event.ps1                                  CLEARING_DELAY for tenant demo
#   .\scripts\send-stream-event.ps1 -Type CAPTURE_DELAY -Acquirer ACQ-001
# Types: CLEARING_DELAY, CAPTURE_DELAY, SETTLEMENT_DELAY, CLEARING_FAILURE
param([string]$Type = 'CLEARING_DELAY', [string]$Acquirer = '', [string]$Tenant = 'demo')
. "$PSScriptRoot\_common.ps1"
if ($Type -notmatch '^[A-Z_]+$' -or $Acquirer -notmatch '^[A-Za-z0-9-]*$' -or $Tenant -notmatch '^[a-z0-9-]+$') { throw 'Invalid characters in arguments' }
$json = '{"tenantId":"' + $Tenant + '","eventType":"' + $Type + '","acquirerId":"' + $Acquirer + '"}'
$json | docker compose exec -T kafka /opt/kafka/bin/kafka-console-producer.sh --bootstrap-server localhost:9092 --topic txn.exception-events
if ($LASTEXITCODE -ne 0) { throw 'Could not publish. Is the streaming profile running (STREAMING_ENABLED=true in .env, then start-local.ps1)?' }
Write-Host "Published to txn.exception-events: $json"
Write-Host "Result: docker compose logs agent-worker --tail 20   (look for 'Stream event')"
