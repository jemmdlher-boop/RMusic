$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression.FileSystem
$packagePath = Join-Path $PSScriptRoot 'rmusic-spotify-youtube.sflx'
$archive = [System.IO.Compression.ZipArchive]::new([System.IO.File]::Open($packagePath, [System.IO.FileMode]::Create), [System.IO.Compression.ZipArchiveMode]::Create)
try {
    foreach ($name in @('manifest.json', 'index.js')) {
        [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive, (Join-Path $PSScriptRoot ('extension/' + $name)), $name) | Out-Null
    }
} finally { $archive.Dispose() }
