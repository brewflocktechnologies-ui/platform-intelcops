# Clears imported transactions and agent history, then re-imports a fresh sample workbook.
# This deletes rows inside the txn database only. It never removes Docker volumes.
param([switch]$Yes)
. "$PSScriptRoot\_common.ps1"
$envMap = Read-DotEnv
if (-not $Yes) {
    $answer = Read-Host "This deletes all imported transactions, investigations and evaluation runs in the local demo database. Type RESET to continue"
    if ($answer -ne 'RESET') { Write-Host "Cancelled."; exit 1 }
}
$sql = "TRUNCATE eval_results, eval_runs, improvement_candidates, proactive_signals, tool_audit, investigation_events, investigation_results, investigation_requests, session_messages, related_transactions, transaction_events, transactions, import_batches; DELETE FROM memory_items WHERE memory_type = 'EPISODIC';"
docker compose exec -T postgres psql -U txn_app -d txn -v ON_ERROR_STOP=1 -c $sql
$base = Get-ApiBase $envMap
$headers = New-ApiHeaders 'admin' $envMap['DEMO_ADMIN_PASSWORD']
$file = Join-Path $script:Root 'sample-data\transactions.xlsx'
Invoke-WebRequest -Uri "$base/api/v1/workbook/sample" -Headers $headers -OutFile $file -UseBasicParsing
# curl.exe ships with Windows 10+; it handles the multipart upload on both PowerShell 5.1 and 7.
$result = curl.exe -s -u "admin:$($envMap['DEMO_ADMIN_PASSWORD'])" -H "X-Requested-With: txn-scripts" -F "file=@$file" "$base/api/v1/imports" | ConvertFrom-Json
Write-Host "Re-imported: $($result.status), $($result.transactionsInserted) transactions, $($result.eventsInserted) events, $($result.orphanEvents) orphan events"
