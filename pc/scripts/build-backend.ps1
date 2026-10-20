$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$goPath = 'C:\Users\Usuario 1\Documents\Codex\2026-08-30\RMusic\work\toolchains\go\bin\go.exe'
if (-not (Test-Path -LiteralPath $goPath)) {
    $goCommand = Get-Command go -ErrorAction SilentlyContinue
    if (-not $goCommand) { throw 'Se requiere Go 1.26.6 o superior para construir el motor de extensiones.' }
    $goPath = $goCommand.Source
}
Push-Location (Join-Path $projectRoot 'backend')
try {
    & $goPath build -o rmusic-backend.exe .
    if ($LASTEXITCODE -ne 0) { throw 'No se pudo construir el motor de extensiones.' }
} finally {
    Pop-Location
}
