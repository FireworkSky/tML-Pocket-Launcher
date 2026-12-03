[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [ValidateSet('mobileglues', 'gl4es', 'angle')]
    [string]$Backend,

    [Parameter(Mandatory = $true)]
    [string]$AssetsRoot,

    [string]$Id = $Backend,
    [string]$DisplayName = '',
    [string]$Description = '',
    [int]$MinAndroidApi = 28,
    [string[]]$Abis = @('arm64-v8a')
)

$ErrorActionPreference = 'Stop'

$requiredByBackend = @{
    mobileglues = @('libmobileglues.so')
    gl4es       = @('libGL_gl4es.so', 'libEGL_gl4es.so')
    angle       = @('libGLESv2_angle.so', 'libEGL_angle.so')
}
$defaultNames = @{
    mobileglues = 'MobileGlues'
    gl4es       = 'GL4ES'
    angle       = 'ANGLE'
}
$defaultDescriptions = @{
    mobileglues = 'Desktop OpenGL to OpenGL ES 3.2 translator (MobileGlues)'
    gl4es       = 'OpenGL compatibility renderer (GL4ES)'
    angle       = 'OpenGL ES over Vulkan renderer (ANGLE)'
}

if (-not $DisplayName) { $DisplayName = $defaultNames[$Backend] }
if (-not $Description) { $Description = $defaultDescriptions[$Backend] }

$requiredFiles = $requiredByBackend[$Backend]
$rendererDir = Join-Path $AssetsRoot 'tml-renderer'
$libraries = @()

foreach ($abi in $Abis) {
    foreach ($fileName in $requiredFiles) {
        $fullPath = Join-Path (Join-Path $rendererDir $abi) $fileName
        if (-not (Test-Path -LiteralPath $fullPath -PathType Leaf)) {
            throw "Missing required $Backend library for ${abi}: $fullPath"
        }
        $hash = (Get-FileHash -Algorithm SHA256 -LiteralPath $fullPath).Hash.ToLowerInvariant()
        $libraries += [ordered]@{
            fileName  = $fileName
            assetPath = "tml-renderer/$abi/$fileName"
            sha256    = $hash
        }
    }
}

$manifest = [ordered]@{
    protocolVersion = 1
    renderers       = @(
        [ordered]@{
            id            = $Id
            displayName   = $DisplayName
            description   = $Description
            backend       = $Backend
            minAndroidApi = $MinAndroidApi
            abis          = $Abis
            libraries     = $libraries
        }
    )
}

New-Item -ItemType Directory -Force -Path $rendererDir | Out-Null
$manifestPath = Join-Path $rendererDir 'manifest.json'
$manifest | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath $manifestPath -Encoding utf8
Write-Output "Generated $manifestPath ($($libraries.Count) library entries for $Backend)"
