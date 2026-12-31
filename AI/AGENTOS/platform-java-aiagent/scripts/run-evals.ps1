# Runs the golden evaluation suite against whatever model the txn-agent alias currently routes to
# and writes the result to evals\reports. Exit code 1 when any case fails.
. "$PSScriptRoot\_common.ps1"
$envMap = Read-DotEnv
$base = Get-ApiBase $envMap
$headers = New-ApiHeaders 'admin' $envMap['DEMO_ADMIN_PASSWORD']
$run = Invoke-RestMethod -Method Post -Uri "$base/api/v1/evaluations/runs" -Headers $headers
Write-Host "Evaluation run $($run.runId) started ..."
$deadline = (Get-Date).AddMinutes(30)
do {
    Start-Sleep -Seconds 3
    $state = Invoke-RestMethod -Uri "$base/api/v1/evaluations/runs/$($run.runId)" -Headers $headers
    Write-Host "  $(@($state.results).Count)/$($state.total) cases scored"
    if ((Get-Date) -gt $deadline) { throw "Evaluation run did not finish within 30 minutes" }
} while ($state.status -ne 'COMPLETED')
New-Item -ItemType Directory -Force -Path (Join-Path $script:Root 'evals\reports') | Out-Null
$out = Join-Path $script:Root "evals\reports\run-$($run.runId).json"
$state | ConvertTo-Json -Depth 12 | Out-File -Encoding utf8 $out
$state.results | Sort-Object caseId | Format-Table caseId, passed, score, toolCalls, latencyMs, @{n = 'failures'; e = { $_.failures -join '; ' } } -AutoSize
Write-Host "Model alias: $($state.modelAlias)   Passed: $($state.passed)/$($state.total)   Report: $out"
if ($state.passed -ne $state.total) { exit 1 }
