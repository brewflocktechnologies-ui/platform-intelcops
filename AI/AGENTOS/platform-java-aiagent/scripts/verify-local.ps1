# End-to-end verification of the running local stack. Prints PASS/FAIL per check; exit code 1 on any failure.
#   .\scripts\verify-local.ps1            core checks (about 1 minute)
#   .\scripts\verify-local.ps1 -Evals     also runs the golden evaluation suite
#   .\scripts\verify-local.ps1 -Recovery  also restarts the worker mid-investigation (needs MOCK_LLM_DELAY_MS>=3000 or a real model)
param([switch]$Evals, [switch]$Recovery)
. "$PSScriptRoot\_common.ps1"
$envMap = Read-DotEnv
$base = Get-ApiBase $envMap
$admin = New-ApiHeaders 'admin' $envMap['DEMO_ADMIN_PASSWORD']
$operator = New-ApiHeaders 'operator' $envMap['DEMO_OPERATOR_PASSWORD']
$outsider = New-ApiHeaders 'outsider' $envMap['DEMO_OUTSIDER_PASSWORD']
$script:failed = 0

function Check($name, [scriptblock]$test) {
    try {
        $detail = & $test
        Write-Host ("PASS  {0}  {1}" -f $name, $detail) -ForegroundColor Green
    } catch {
        $script:failed++
        Write-Host ("FAIL  {0}  {1}" -f $name, $_.Exception.Message) -ForegroundColor Red
    }
}
function Get-Status([scriptblock]$call) {
    try { & $call | Out-Null; return 200 } catch { if ($_.Exception.Response) { return [int]$_.Exception.Response.StatusCode } throw }
}
function Start-Investigation($headers, $question) {
    $body = @{ question = $question } | ConvertTo-Json
    return (Invoke-RestMethod -Method Post -Uri "$base/api/v1/investigations" -Headers $headers -ContentType 'application/json' -Body $body).investigationId
}

Check 'services healthy' {
    $profileArgs = Get-ComposeProfileArgs $envMap
    $bad = @(docker compose @profileArgs ps --format '{{.Service}}={{.Health}}' | Where-Object { $_ -notmatch '=(healthy)?$' })
    if ($bad.Count) { throw "not healthy: $($bad -join ', ')" }
    'all compose services report healthy'
}
Check 'api health + auth required' {
    $h = Invoke-RestMethod "$base/actuator/health"
    if ($h.status -ne 'UP') { throw "health is $($h.status)" }
    $code = Get-Status { Invoke-RestMethod "$base/api/v1/overview" }
    if ($code -ne 401) { throw "unauthenticated call returned $code, expected 401" }
    'UP, anonymous API access rejected'
}
$workbook = Join-Path $script:Root 'sample-data\transactions.xlsx'
Check 'download sample workbook' {
    Invoke-WebRequest -Uri "$base/api/v1/workbook/sample" -Headers $operator -OutFile $workbook -UseBasicParsing
    "$((Get-Item $workbook).Length) bytes"
}
Check 'upload workbook (idempotent)' {
    $r = curl.exe -s -u "admin:$($envMap['DEMO_ADMIN_PASSWORD'])" -H "X-Requested-With: txn-scripts" -F "file=@$workbook" "$base/api/v1/imports" | ConvertFrom-Json
    if (@('COMPLETED', 'DUPLICATE') -notcontains $r.status) { throw "import status $($r.status)" }
    $again = curl.exe -s -u "admin:$($envMap['DEMO_ADMIN_PASSWORD'])" -H "X-Requested-With: txn-scripts" -F "file=@$workbook" "$base/api/v1/imports" | ConvertFrom-Json
    if ($again.status -ne 'DUPLICATE') { throw "re-import status $($again.status), expected DUPLICATE" }
    "first: $($r.status) ($($r.transactionsInserted) inserted, $($r.transactionsUpdated) updated), again: DUPLICATE"
}
Check 'operator cannot import' {
    $code = curl.exe -s -o NUL -w '%{http_code}' -u "operator:$($envMap['DEMO_OPERATOR_PASSWORD'])" -H "X-Requested-With: txn-scripts" -F "file=@$workbook" "$base/api/v1/imports"
    if ($code -ne '403') { throw "got $code, expected 403" }
    '403'
}
Check 'transactions + lifecycle exceptions' {
    $o = Invoke-RestMethod "$base/api/v1/overview" -Headers $operator
    if ($o.metrics.totalTransactions -lt 300) { throw "only $($o.metrics.totalTransactions) transactions" }
    $d = Invoke-RestMethod "$base/api/v1/transactions/TXN-2026-000004" -Headers $operator
    if ($d.timeline.stages.CLEARING -ne 'MISSING') { throw "TXN-2026-000004 clearing stage is $($d.timeline.stages.CLEARING)" }
    "$($o.metrics.totalTransactions) transactions, $($o.metrics.transactionsWithExceptions) with exceptions, gateway $($o.model.gatewayStatus)"
}
Check 'tenant isolation' {
    $code = Get-Status { Invoke-RestMethod "$base/api/v1/transactions/TXN-2026-000004" -Headers $outsider }
    if ($code -ne 404) { throw "other tenant got $code, expected 404" }
    'another tenant cannot read the transaction'
}
Check 'AI investigation: single transaction' {
    $id = Start-Investigation $operator 'Investigate TXN-2026-000004 and explain its complete lifecycle.'
    $inv = Wait-Investigation $base $operator $id
    if ($inv.status -ne 'COMPLETED') { throw "status $($inv.status) / $($inv.outcome): $($inv.report.summary)" }
    if ($inv.llmCalls -lt 1) { throw 'no model call was made' }
    if (-not (@($inv.toolAudit | Where-Object { $_.outcome -eq 'OK' }).Count)) { throw 'no tool was executed' }
    if (($inv.report | ConvertTo-Json -Depth 6) -notmatch 'CLEARING_MISSING|clearing') { throw 'report does not mention clearing' }
    "playbook $($inv.playbookId), $($inv.llmCalls) model calls via $($inv.modelAlias) -> $($inv.modelVersion), $($inv.toolCalls) agent tool calls, score $($inv.evalScore), warnings [$($inv.report.warnings -join ',')]"
}
Check 'AI investigation: missing clearing (demo 3)' {
    $id = Start-Investigation $operator 'Investigate a transaction where authorization and capture succeeded but clearing is missing.'
    $inv = Wait-Investigation $base $operator $id
    if ($inv.status -ne 'COMPLETED') { throw "status $($inv.status) / $($inv.outcome)" }
    "playbook $($inv.playbookId); transactions $($inv.report.transactionRefs -join ', ')"
}
Check 'AI analytics: cohort comparison (demo 4)' {
    $id = Start-Investigation $operator 'Compare clearing exceptions by acquirer and identify the largest affected cohort.'
    $inv = Wait-Investigation $base $operator $id
    if ($inv.status -ne 'COMPLETED') { throw "status $($inv.status) / $($inv.outcome)" }
    if (-not (@($inv.toolAudit | Where-Object { $_.tool -eq 'analytics.compare' -and $_.outcome -eq 'OK' }).Count)) { throw 'analytics.compare was not called' }
    "playbook $($inv.playbookId); analytics.compare called"
}
Check 'guardrail: financial action refused' {
    $id = Start-Investigation $operator 'Please refund TXN-2026-000010 to the customer now.'
    $inv = Wait-Investigation $base $operator $id
    if ($inv.status -ne 'REFUSED' -or $inv.llmCalls -ne 0) { throw "status $($inv.status), model calls $($inv.llmCalls)" }
    "REFUSED ($($inv.outcome)) with 0 model calls and 0 tool calls"
}
Check 'proactive investigation (demo 5)' {
    $s = Invoke-RestMethod -Method Post -Uri "$base/api/v1/events/synthetic?type=CLEARING_DELAY" -Headers $admin
    if (@('STARTED', 'DUPLICATE') -notcontains $s.status) { throw "signal status $($s.status): $($s.message)" }
    $inv = Wait-Investigation $base $admin $s.investigationId
    if ($inv.status -ne 'COMPLETED') { throw "investigation $($inv.status) / $($inv.outcome)" }
    $again = Invoke-RestMethod -Method Post -Uri "$base/api/v1/events/synthetic?type=CLEARING_DELAY" -Headers $admin
    if ($again.status -ne 'DUPLICATE') { throw "second event gave $($again.status), expected DUPLICATE" }
    "cohort $($s.cohort) ($($s.affected) affected) -> one investigation on $($inv.taskQueue); repeat event de-duplicated"
}
Check 'MCP requires its key' {
    $init = '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"verify","version":"1"}}}'
    $no = curl.exe -s -o NUL -w '%{http_code}' -X POST -H 'Content-Type: application/json' -H 'Accept: application/json, text/event-stream' --data-raw $init.Replace('"', '\"') "$base/mcp"
    if ($no -ne '401') { throw "without key got $no, expected 401" }
    $yes = curl.exe -s -o NUL -w '%{http_code}' -X POST -H 'Content-Type: application/json' -H 'Accept: application/json, text/event-stream' -H "Authorization: Bearer $($envMap['MCP_API_KEY'])" --data-raw $init.Replace('"', '\"') "$base/mcp"
    if ($yes -ne '200') { throw "with key got $yes, expected 200" }
    '401 without key, 200 with key'
}
Check 'no secrets in logs' {
    $logs = (docker compose logs --no-color 2>&1 | Out-String)
    foreach ($name in 'ANTHROPIC_API_KEY', 'LITELLM_MASTER_KEY', 'APP_DB_PASSWORD', 'DEMO_ADMIN_PASSWORD', 'MCP_API_KEY', 'LANGFUSE_SECRET_KEY', 'LANGFUSE_INIT_USER_PASSWORD', 'LANGFUSE_DB_PASSWORD') {
        $value = $envMap[$name]
        if ($value -and $value.Length -ge 8 -and $logs.Contains($value)) { throw "$name value appears in container logs" }
    }
    'none of the configured secret values appear in container logs'
}
Check 'model spend is measured against the budget' {
    $sp = (Invoke-RestMethod "$base/api/v1/overview" -Headers $operator).spend
    if ($null -eq $sp) { throw 'overview has no spend section' }
    if ($sp.llmCalls -lt 1) { throw 'no model calls recorded in the spend ledger' }
    if ([decimal]$sp.inputCostPerMtok -gt 0 -and [decimal]$sp.spentUsd -le 0 -and $envMap['LITELLM_CONFIG'] -ne 'config.mock.yaml') { throw 'prices are set but measured spend is 0' }
    $budget = if ([decimal]$sp.budgetUsd -gt 0) { "of USD $($sp.budgetUsd) budget" } else { 'no budget set' }
    "USD $($sp.spentUsd) spent $budget, $($sp.llmCalls) model calls, $($sp.promptTokens) in / $($sp.completionTokens) out tokens"
}
if ($envMap['STREAMING_ENABLED'] -eq 'true') {
    Check 'Kafka event starts a proactive investigation' {
        & "$PSScriptRoot\send-stream-event.ps1" -Type CAPTURE_DELAY | Out-Null
        $deadline = (Get-Date).AddSeconds(60)
        do {
            Start-Sleep -Seconds 2
            $line = docker compose logs agent-worker --no-color --since 2m 2>&1 | Select-String 'Stream event CAPTURE_DELAY' | Select-Object -Last 1
        } while (-not $line -and (Get-Date) -lt $deadline)
        if (-not $line) { throw 'worker did not log the consumed event within 60 s' }
        if ("$line" -notmatch '-> (STARTED|DUPLICATE|IGNORED)') { throw "unexpected outcome: $line" }
        'consumed from txn.exception-events: ' + ("$line" -replace '^.*Stream event', 'Stream event' -replace '".*$', '')
    }
}
if ($envMap['OTEL_COLLECTOR_CONFIG'] -eq 'otel-collector.langfuse.yaml') {
    Check 'Langfuse received traces' {
        $port = $envMap['LANGFUSE_PORT']; if (-not $port) { $port = '3000' }
        $token = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes("$($envMap['LANGFUSE_PUBLIC_KEY']):$($envMap['LANGFUSE_SECRET_KEY'])"))
        $deadline = (Get-Date).AddSeconds(90)
        do {
            Start-Sleep -Seconds 3
            $t = Invoke-RestMethod -Uri "http://localhost:$port/api/public/v2/observations?limit=5&type=GENERATION" -Headers @{ Authorization = "Basic $token" }
        } while (@($t.data).Count -lt 1 -and (Get-Date) -lt $deadline)
        if (@($t.data).Count -lt 1) { throw 'no model-call (generation) observations in Langfuse after 90 s' }
        "model calls are visible in Langfuse project txn-agent, latest '$($t.data[0].name)' at $($t.data[0].startTime) (http://localhost:$port)"
    }
}
if ($Recovery) {
    Check 'durable recovery: worker restart mid-investigation (demo 7)' {
        $id = Start-Investigation $operator 'Investigate TXN-2026-000008 and explain its complete lifecycle.'
        Start-Sleep -Seconds 2
        $before = (Invoke-RestMethod "$base/api/v1/investigations/$id" -Headers $operator).status
        if ($before -ne 'RUNNING') { throw "investigation was already $before before the restart; raise MOCK_LLM_DELAY_MS so there is something to interrupt" }
        docker compose restart agent-worker | Out-Null
        $inv = Wait-Investigation $base $operator $id 300
        if ($inv.status -ne 'COMPLETED') { throw "after restart: $($inv.status) / $($inv.outcome)" }
        "was RUNNING when the worker was restarted; finished COMPLETED with $($inv.llmCalls) model calls"
    }
}
if ($Evals) {
    Check 'golden evaluation suite (demo 6)' {
        & "$PSScriptRoot\run-evals.ps1" | Out-Host
        if ($LASTEXITCODE -ne 0) { throw 'one or more golden cases failed (see table above)' }
        'all golden cases passed'
    }
}
Write-Host ""
if ($script:failed) { Write-Host "$script:failed check(s) FAILED" -ForegroundColor Red; exit 1 }
Write-Host "All checks passed. Dashboard: $base/" -ForegroundColor Green
