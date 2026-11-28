<#
  Empaqueta el canal RMusic para Roku en out\RMusic-Roku.zip (instalable desde el modo
  desarrollador de la tele: http://IP-DEL-ROKU -> "Upload" -> "Install").

  Uso:
    powershell -ExecutionPolicy Bypass -File .\empaquetar.ps1
    powershell -ExecutionPolicy Bypass -File .\empaquetar.ps1 -Instalar -Ip 192.168.1.50

  Con -Instalar sube el zip a la tele. La contraseña de desarrollador se pide al momento
  (no se guarda en ningún archivo). El usuario del instalador de Roku siempre es "rokudev".
#>
param(
    [switch]$Instalar,
    [string]$Ip = ""
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$out = Join-Path $root "out"
$zip = Join-Path $out "RMusic-Roku.zip"
$stage = Join-Path $out "paquete"

# Solo lo que el canal necesita: manifest, source, components, images.
if (Test-Path $stage) { Remove-Item -Recurse -Force $stage }
New-Item -ItemType Directory -Force $stage | Out-Null
Copy-Item (Join-Path $root "manifest") $stage
foreach ($dir in @("source", "components", "images")) {
    Copy-Item -Recurse (Join-Path $root $dir) (Join-Path $stage $dir)
}

if (Test-Path $zip) { Remove-Item -Force $zip }
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
# Rutas con "/" (Roku no acepta "\" dentro del zip) y el manifest en la raíz.
$archive = [System.IO.Compression.ZipFile]::Open($zip, [System.IO.Compression.ZipArchiveMode]::Create)
try {
    Get-ChildItem -Recurse -File $stage | ForEach-Object {
        $relative = $_.FullName.Substring($stage.Length + 1).Replace("\", "/")
        [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive, $_.FullName, $relative, [System.IO.Compression.CompressionLevel]::Optimal) | Out-Null
    }
} finally {
    $archive.Dispose()
}
Remove-Item -Recurse -Force $stage
$size = [math]::Round((Get-Item $zip).Length / 1KB)
Write-Host "Paquete listo: $zip ($size KB)"

if ($Instalar) {
    if ($Ip -eq "") { $Ip = Read-Host "IP de la tele Roku (Ajustes > Red > Acerca de)" }
    $curl = Get-Command curl.exe -ErrorAction SilentlyContinue
    if (-not $curl) { throw "Hace falta curl.exe (incluido en Windows 10 y 11)." }
    # Primero se comprueba la contraseña con una petición pequeña (hasta 3 intentos): con una
    # contraseña incorrecta la tele corta la subida del zip a medias ("Connection was aborted").
    # La contraseña puede venir en la variable de entorno ROKU_DEV_PASSWORD (solo para esa
    # ejecución; nunca se guarda en ningún archivo). Si no, se pide al momento.
    $password = $null
    for ($try = 1; $try -le 3; $try++) {
        if ($try -eq 1 -and $env:ROKU_DEV_PASSWORD) {
            $candidate = $env:ROKU_DEV_PASSWORD
        } else {
            $secure = Read-Host "Contraseña de desarrollador de la tele" -AsSecureString
            $candidate = [Runtime.InteropServices.Marshal]::PtrToStringAuto([Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure))
        }
        $code = & curl.exe --silent --output NUL --write-out "%{http_code}" --digest --user "rokudev:$candidate" "http://$Ip/plugin_install"
        if ($code -eq "200") { $password = $candidate; break }
        if ($code -eq "401") { Write-Host "Contraseña incorrecta (usuario rokudev). Inténtalo de nuevo." }
        else { Write-Host "La tele no respondió bien (HTTP $code). ¿Es correcta la IP $Ip?" }
    }
    if ($null -eq $password) { throw "No se pudo entrar al instalador de la tele." }
    Write-Host "Instalando en http://$Ip ..."
    $result = (& curl.exe --silent --show-error --digest --user "rokudev:$password" `
        -F "mysubmit=Install" -F "archive=@$zip" "http://$Ip/plugin_install") -join "`n"
    $password = $null
    if ($result -match "Install Success|Identical to previous version") {
        Write-Host "Instalado. El canal RMusic se abre solo en la tele."
    } else {
        $message = ""
        if ($result) {
            $message = ([regex]::Matches($result, "<font color=`"red`">([^<]+)</font>") | ForEach-Object { $_.Groups[1].Value }) -join " "
        }
        if ($message -eq "") { $message = "Respuesta inesperada de la tele; vuelve a intentarlo." }
        throw "La tele no aceptó el paquete: $message"
    }
}
