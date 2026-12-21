[CmdletBinding()]
param(
    [switch]$Android,
    [switch]$Assemble
)

$ErrorActionPreference = 'Stop'
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
Push-Location $repoRoot
try {
    & (Join-Path $PSScriptRoot 'check-layout.ps1')
    & python (Join-Path $PSScriptRoot 'test_feature_boundaries.py')
    if ($LASTEXITCODE -ne 0) { throw 'Dependency checker tests failed' }
    # The external patch project shares the launcher framework but lives outside managed/.
    $previousProps = $env:DirectoryBuildPropsPath
    try {
        $env:DirectoryBuildPropsPath = Join-Path $repoRoot 'managed/Directory.Build.props'
        dotnet build MobileLauncher.slnx -c Release
        if ($LASTEXITCODE -ne 0) { throw 'Managed build failed' }
        dotnet format whitespace MobileLauncher.slnx --no-restore --verify-no-changes --verbosity quiet
        $formatFailed = $LASTEXITCODE -ne 0
        if ($formatFailed) { Write-Warning 'Managed whitespace check failed. Continuing independent checks.' }
    } finally { $env:DirectoryBuildPropsPath = $previousProps }
    if ($Android -or $Assemble) {
        & (Join-Path $PSScriptRoot 'check-runtime.ps1')
        Push-Location (Join-Path $repoRoot 'android')
        try {
            $tasks = @('--console=plain', ':app:testDebugUnitTest')
            if ($Assemble) { $tasks += ':app:assembleDebug' }
            & .\gradlew.bat @tasks
            if ($LASTEXITCODE -ne 0) { throw 'Android checks failed' }
        } finally { Pop-Location }
    }
    if ($Assemble) {
        & (Join-Path $PSScriptRoot 'check-apk.ps1') -ApkPath (Join-Path $repoRoot 'android/app/build/outputs/apk/debug/app-arm64-v8a-debug.apk')
    }
    if ($formatFailed) { throw 'Managed formatting check failed. See the WHITESPACE diagnostics above.' }
} finally { Pop-Location }
