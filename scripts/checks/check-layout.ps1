[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$sourceRoot = Join-Path $repoRoot 'android/app/src/main/java'
foreach ($required in @('android/settings.gradle.kts', 'MobileLauncher.slnx', 'managed/Directory.Build.props', '.editorconfig', '.gitattributes', 'docs/architecture.md', 'docs/code-style.md')) {
    if (-not (Test-Path -LiteralPath (Join-Path $repoRoot $required))) { throw "Missing project entry: $required" }
}
& python (Join-Path $PSScriptRoot 'check_feature_boundaries.py')
if ($LASTEXITCODE -ne 0) { throw 'Installation or release dependency check failed' }
$proguard = [IO.File]::ReadAllText((Join-Path $repoRoot 'android/app/proguard-rules.pro')) -replace '(?m)#.*$', ''
$proguard = $proguard -replace '\s+', ' '
$converter = 'app.com.tmlpocket.feature.installation.MobileTerrariaConverter'
$progress = 'app.com.tmlpocket.feature.installation.platform.MobileTerrariaPackage$Progress'
foreach ($rule in @("-keep class $converter { *; }", "-keep interface $progress { *; }", "-keep class * implements $progress { boolean update(java.lang.String, int, int); }")) {
    if (-not $proguard.Contains($rule)) { throw "Missing PE converter JNI keep rule: $rule" }
}
$managedRoot = Join-Path $repoRoot 'managed'
Get-ChildItem -LiteralPath $managedRoot -Recurse -File -Filter '*.cs' |
    Where-Object { $_.FullName -notmatch '[\\/](bin|obj)[\\/]' } |
    ForEach-Object {
        $text = [IO.File]::ReadAllText($_.FullName)
        $declaration = [regex]::Match($text, '(?m)^namespace\s+([\w.]+);')
        if ($declaration.Success) {
            $expected = $_.DirectoryName.Substring($managedRoot.Length + 1).Replace('\', '.').Replace('/', '.')
            # Gameplay retains the MobileJoystick hook namespace. SaveCore organizes
            # its readers by format while sharing internal models in the root namespace.
            if ($expected -match '^MobileLauncher\.Gameplay(\.|$)') {
                $expected = 'MobileJoystick'
            } elseif ($expected -match '^MobileLauncher\.SaveCore\.(Mods|Players|Worlds)$') {
                $expected = 'MobileLauncher.SaveCore'
            }
            if ($declaration.Groups[1].Value -cne $expected) { throw "Managed namespace must be $expected in $($_.FullName)" }
        }
        if ($text -match 'TmlAndroidBootstrap|TmlAndroidHost|FnaTemplate') { throw "Retired managed namespace: $($_.FullName)" }
    }
foreach ($root in @($sourceRoot)) {
    Get-ChildItem -LiteralPath $root -Recurse -File -Filter '*.kt' | ForEach-Object {
        $text = [IO.File]::ReadAllText($_.FullName)
        $declaration = [regex]::Match($text, '(?m)^package\s+([\w.]+)')
        if (-not $declaration.Success) { throw "Missing Kotlin package: $($_.FullName)" }
        $expected = Join-Path $root ($declaration.Groups[1].Value.Replace('.', '/') + '/' + $_.Name)
        if ([IO.Path]::GetFullPath($expected) -ne $_.FullName) { throw "Kotlin package does not match directory: $($_.FullName)" }
        if ($text -match 'com\.example\.fnatemplate') { throw "Template namespace remains in source: $($_.FullName)" }
    }
}
$gradle = [IO.File]::ReadAllText((Join-Path $repoRoot 'android/app/build.gradle.kts'))
if ($gradle -match 'build-tmodloader|prepare-game|FnaTemplate\.csproj') { throw 'Retired source-build dependency remains active' }
if ($gradle -notmatch 'applicationId\s*=\s*"app\.com\.tmlpocket"' -or $gradle -notmatch 'namespace\s*=\s*"app\.com\.tmlpocket"') {
    throw 'Application ID and source namespace must both be app.com.tmlpocket'
}
$native = [IO.File]::ReadAllText((Join-Path $repoRoot 'android/native/src/dotnet/dotnet_launcher.cpp'))
if ($native -notmatch 'Java_app_com_tmlpocket_core_platform_NativeCoreClr_nativeLaunch') { throw 'JNI names do not match the Kotlin source namespace' }
Write-Output 'PASS: project entries, package/namespace directories, feature boundaries, JNI namespace and launcher-only build'
