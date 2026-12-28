
$ErrorActionPreference = "Stop"

$Root = "E:\AGENTICAI\platform-intelcops"

if (-not (Test-Path -LiteralPath $Root)) {
    throw "Repository does not exist: $Root"
}

Set-Location -LiteralPath $Root

if (-not (Test-Path -LiteralPath (Join-Path $Root ".git"))) {
    throw "Git repository not detected."
}

$Folders = @(
    "UIUX",
    "FE/APPS",
    "FE/LIBS",
    "BE/BFFS",
    "BE/SERVICES",
    "AI/RAG",
    "DATA/DB",
    "AI/AGENTOS",
    "INFRA",
    "LOCAL",
    "SKILLS",
    "QA",
    "DOCS",
    "QUALITY",
    "tools/scripts",
    "tools/generators",
    ".github/workflows"
)

foreach ($Folder in $Folders) {
    $Path = Join-Path $Root $Folder

    New-Item -ItemType Directory -Path $Path -Force |
        Out-Null

    $KeepFile = Join-Path $Path ".gitkeep"

    if (-not (Test-Path -LiteralPath $KeepFile)) {
        New-Item -ItemType File -Path $KeepFile |
            Out-Null
    }

    Write-Host "Created: $Folder" -ForegroundColor Green
}

Write-Host "`nPlatform folders created successfully!" `
    -ForegroundColor Green

Write-Host "`nResulting directory structure:" -ForegroundColor Cyan

tree $Root /A
