param([string]$JdkPath = $env:JAVA_HOME)
$ErrorActionPreference = 'Stop'
if (-not $JdkPath -or -not (Test-Path -LiteralPath (Join-Path $JdkPath 'bin/java.exe'))) {
    throw 'Indica un JDK con -JdkPath o JAVA_HOME.'
}
$projectRoot = Split-Path -Parent $PSScriptRoot
$oldJavaHome = $env:JAVA_HOME
$oldJavaOptions = $env:JAVA_TOOL_OPTIONS
try {
    $env:JAVA_HOME = $JdkPath
    # An unavailable Unix socket directory makes Windows Java use its TCP fallback.
    # The path is deliberately not created; no system configuration is modified.
    $socketPath = Join-Path $projectRoot 'work/no-unix-socket-parent/unavailable'
    if (Test-Path -LiteralPath $socketPath) { throw 'La ruta de fallback de sockets debe permanecer ausente.' }
    $env:JAVA_TOOL_OPTIONS = "$oldJavaOptions `"-Djdk.net.unixdomain.tmpdir=$socketPath`""
    Push-Location $projectRoot
    try {
        & .\gradlew.bat :app:assembleDebug :app:lintDebug --console=plain --no-daemon
        if ($LASTEXITCODE -ne 0) { throw "La compilación falló ($LASTEXITCODE)." }
    } finally { Pop-Location }
} finally {
    $env:JAVA_HOME = $oldJavaHome
    $env:JAVA_TOOL_OPTIONS = $oldJavaOptions
}
