# Regenerates sample-data\transactions.xlsx (320 synthetic transactions, anchored at the current time).
. "$PSScriptRoot\_common.ps1"
& .\mvnw.cmd -q -B compile exec:java "-Dexec.mainClass=com.intelcops.txnagent.excel.WorkbookGenerator" "-Dexec.args=sample-data/transactions.xlsx"
Get-Item sample-data\transactions.xlsx | Select-Object Name, Length, LastWriteTime
