[CmdletBinding()]
param([Parameter(Mandatory)][string]$Destination, [switch]$Dotnet11)

$ErrorActionPreference = 'Stop'
$vendor = Join-Path $PSScriptRoot '../../external/monomod'
$source = if ($Dotnet11) { Join-Path $PSScriptRoot '../../external/monomod-arm32/MonoMod.Core.dll' }
    else { Join-Path $vendor 'MonoMod.Core.dll' }
$expectedHash = if ($Dotnet11) { '2BC61F9CA6FEAA2C4177BE4FF6CF232DBE17F04CCAD59B8C49054F006B91E4D8' }
    else { 'F1972230AAB7EC30E60CA43BCBE18F99853D17ED5B3DC1281EE33CC0317654FD' }
# This adapter targets the native post-compilation callback ABI in the vendored assembly.
$sha256 = [Security.Cryptography.SHA256]::Create()
try {
    $hash = [BitConverter]::ToString($sha256.ComputeHash([IO.File]::ReadAllBytes($source))).Replace('-', '')
} finally {
    $sha256.Dispose()
}
if ($hash -ne $expectedHash) {
    throw 'Review the native JIT callback ABI for this version of MonoMod.Core.'
}
Add-Type -Path (Join-Path $vendor 'Mono.Cecil.dll')
$module = [Mono.Cecil.ModuleDefinition]::ReadModule($source)
try {
    $android = $module.GetType('MonoMod.Core.Platforms.Systems.AndroidSystem')
    if ($Dotnet11) {
        # Android exposes libc cacheflush on ARMv7. ARM64 uses the NDK instruction-cache builtin.
        $flush = $android.Methods | Where-Object Name -eq 'CacheFlush'
        $jit = $android.Methods | Where-Object Name -eq 'GetLauncherConfig'
        $flush.PInvokeInfo.Module = $jit.PInvokeInfo.Module
        $flush.PInvokeInfo.EntryPoint = 'tml_monomod_flush_cache'
        $module.Write($Destination)
        return
    }

    $features = $android.Methods | Where-Object Name -eq 'get_Features'
    $il = $features.Body.GetILProcessor()
    $ret = $features.Body.Instructions[-1]
    $il.InsertBefore($ret, $il.Create([Mono.Cecil.Cil.OpCodes]::Ldc_I4, [int]16)) # MayUseNativeJitHooks
    $il.InsertBefore($ret, $il.Create([Mono.Cecil.Cil.OpCodes]::Or))

    $nativeLibrary = [Mono.Cecil.ModuleReference]::new('libmain.so')
    $module.ModuleReferences.Add($nativeLibrary)
    $import = [Mono.Cecil.MethodDefinition]::new('AndroidJitConfig',
        [Mono.Cecil.MethodAttributes]'Private, Static, PInvokeImpl', $module.TypeSystem.IntPtr)
    $import.Parameters.Add([Mono.Cecil.ParameterDefinition]::new($module.TypeSystem.Int32))
    $import.PInvokeInfo = [Mono.Cecil.PInvokeInfo]::new([Mono.Cecil.PInvokeAttributes]::CallConvCdecl,
        'tml_monomod_jit_config', $nativeLibrary)
    $import.IsPreserveSig = $true
    $android.Methods.Add($import)

    $getter = $android.Methods | Where-Object Name -eq 'GetNativeJitHookConfig'
    $getter.Body.Instructions.Clear()
    $il = $getter.Body.GetILProcessor()
    $il.Emit([Mono.Cecil.Cil.OpCodes]::Ldarg_1)
    $il.Emit([Mono.Cecil.Cil.OpCodes]::Call, $import)
    $il.Emit([Mono.Cecil.Cil.OpCodes]::Ret)
    $module.Write($Destination)
} finally {
    $module.Dispose()
}
