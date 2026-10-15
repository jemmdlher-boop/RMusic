$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression.FileSystem
& node (Join-Path $PSScriptRoot 'scripts/bundle.cjs')
if ($LASTEXITCODE -ne 0) { throw 'No se pudo generar la extensión' }
$packagePath = Join-Path $PSScriptRoot 'rmusic-spotify-youtube.sflx'
$archive = [System.IO.Compression.ZipArchive]::new([System.IO.File]::Open($packagePath, [System.IO.FileMode]::Create), [System.IO.Compression.ZipArchiveMode]::Create)
try {
    foreach ($name in @('manifest.json', 'index.js')) {
        [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive, (Join-Path $PSScriptRoot ('extension/' + $name)), $name) | Out-Null
    }
    [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive, (Join-Path $PSScriptRoot 'vendor/LICENSE'), 'LICENSE') | Out-Null
    [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive, (Join-Path $PSScriptRoot 'NOTICE'), 'NOTICE') | Out-Null
} finally { $archive.Dispose() }
