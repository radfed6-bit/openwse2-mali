# Compiles the game's post effects (postFX.fx: HDR, depth of field, FXAA, SMAA, sharpening) for
# the phone, 2026-12-05.
#
#   powershell -ExecutionPolicy Bypass -File tools\compile_post_effects.ps1 -Game <Warband folder> -Out <folder>
#
# The game builds these from HLSL source (D3DXCreateEffectFromFileA in
# rglRenderer::initPostFxShaders), which only Windows' D3DX can compile, and it passes the scene's
# post effect values (postfx.txt: tone mapping, exposure, bloom) as defines, so it builds them
# again whenever the scene's values change. Here each FXAA / SMAA / sharpening setting is compiled
# once with Windows' own d3dx9_43.dll, with those values read from four float4 parameters
# instead: the layer that stands in for D3DX on the phone (shim_d3d9.h) finds the compiled file
# by the source and the settings, and sets the four parameters from the values the game asked
# for. The file's own editor mode (ENABLE_EDITOR) feeds the values in the same way.
#
# Writes <Out>\<16 hex digits>.fxo per source and setting (the key, post_effect.h), for the game
# folder's PostFx.fx and each module's own. Prints how many it compiled; exits 1 when none did.
param(
    [Parameter(Mandatory = $true)][string]$Game,
    [Parameter(Mandatory = $true)][string]$Out
)
$ErrorActionPreference = "Stop"

Add-Type -Language CSharp @"
using System;
using System.Runtime.InteropServices;
public static class WseFx {
    [StructLayout(LayoutKind.Sequential)] public struct Macro { public IntPtr Name, Definition; }
    [DllImport("d3dx9_43.dll", CharSet = CharSet.Ansi)]
    static extern int D3DXCreateEffectCompiler(byte[] src, uint len, Macro[] defines, IntPtr include,
                                                uint flags, out IntPtr compiler, out IntPtr errors);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)]
    delegate int CompileEffectFn(IntPtr self, uint flags, out IntPtr effect, out IntPtr errors);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate IntPtr BufPtrFn(IntPtr self);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate uint BufSizeFn(IntPtr self);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate uint ReleaseFn(IntPtr self);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)]
    delegate int IncludeOpenFn(IntPtr self, int includeType, [MarshalAs(UnmanagedType.LPStr)] string fileName,
                               IntPtr parentData, out IntPtr data, out uint bytes);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)]
    delegate int IncludeCloseFn(IntPtr self, IntPtr data);
    // Minimal COM ID3DXInclude vtable (Open, Close) so DLC modules (e.g. Napoleonic Wars) can
    // `#include "postFX_WSE2.fx"`, `"Fxaa3_11.h"`, and `"SMAA.hlsl"` from the game root folder.
    sealed class FallbackInclude : IDisposable {
        readonly string primaryDir, fallbackDir;
        readonly IncludeOpenFn openDel;
        readonly IncludeCloseFn closeDel;
        readonly IntPtr vtablePtr, objPtr;
        public IntPtr Ptr { get { return objPtr; } }
        public FallbackInclude(string primary, string fallback) {
            primaryDir = primary;
            fallbackDir = fallback;
            openDel = new IncludeOpenFn(Open);
            closeDel = new IncludeCloseFn(Close);
            vtablePtr = Marshal.AllocHGlobal(IntPtr.Size * 2);
            Marshal.WriteIntPtr(vtablePtr, 0, Marshal.GetFunctionPointerForDelegate(openDel));
            Marshal.WriteIntPtr(vtablePtr, IntPtr.Size, Marshal.GetFunctionPointerForDelegate(closeDel));
            objPtr = Marshal.AllocHGlobal(IntPtr.Size);
            Marshal.WriteIntPtr(objPtr, 0, vtablePtr);
        }
        int Open(IntPtr self, int includeType, string fileName, IntPtr parentData, out IntPtr data, out uint bytes) {
            data = IntPtr.Zero; bytes = 0;
            string p = System.IO.Path.Combine(primaryDir, fileName);
            if (!System.IO.File.Exists(p) && !string.IsNullOrEmpty(fallbackDir)) {
                string fb = System.IO.Path.Combine(fallbackDir, fileName);
                if (System.IO.File.Exists(fb)) p = fb;
            }
            if (!System.IO.File.Exists(p)) return unchecked((int)0x80004005);
            byte[] raw = System.IO.File.ReadAllBytes(p);
            data = Marshal.AllocHGlobal(raw.Length > 0 ? raw.Length : 1);
            if (raw.Length > 0) Marshal.Copy(raw, 0, data, raw.Length);
            bytes = (uint)raw.Length;
            return 0;
        }
        int Close(IntPtr self, IntPtr data) {
            if (data != IntPtr.Zero) Marshal.FreeHGlobal(data);
            return 0;
        }
        public void Dispose() {
            Marshal.FreeHGlobal(objPtr);
            Marshal.FreeHGlobal(vtablePtr);
            GC.KeepAlive(openDel);
            GC.KeepAlive(closeDel);
        }
    }
    static T Method<T>(IntPtr obj, int slot) {
        IntPtr vt = Marshal.ReadIntPtr(obj);
        return (T)(object)Marshal.GetDelegateForFunctionPointer(Marshal.ReadIntPtr(vt, slot * IntPtr.Size), typeof(T));
    }
    static byte[] Take(IntPtr buf) {
        if (buf == IntPtr.Zero) return new byte[0];
        try {
            IntPtr p = Method<BufPtrFn>(buf, 3)(buf);
            uint n = Method<BufSizeFn>(buf, 4)(buf);
            byte[] b = new byte[n];
            if (n > 0 && p != IntPtr.Zero) Marshal.Copy(p, b, 0, (int)n);
            return b;
        } finally {
            Method<ReleaseFn>(buf, 2)(buf);
        }
    }
    // FNV-1a, 64 bits: the key the phone computes for the same source and settings (shim_d3d9.h).
    public static ulong Fnv(ulong h, byte[] bytes) {
        unchecked { foreach (byte b in bytes) { h ^= b; h *= 1099511628211UL; } }
        return h;
    }
    // Compiles `src` (HLSL; #include resolves against primaryDir then fallbackDir) to fx_2_0 bytes,
    // or returns null with the compiler's messages in `log`.
    public static byte[] Compile(byte[] src, string[] names, string[] values, uint flags,
                                 string primaryDir, string fallbackDir, out string log) {
        Macro[] m = new Macro[names.Length + 1];
        IntPtr[] keep = new IntPtr[names.Length * 2];
        for (int i = 0; i < names.Length; ++i) {
            keep[2 * i] = Marshal.StringToHGlobalAnsi(names[i]);
            keep[2 * i + 1] = Marshal.StringToHGlobalAnsi(values[i]);
            m[i].Name = keep[2 * i];
            m[i].Definition = keep[2 * i + 1];
        }
        using (var inc = new FallbackInclude(primaryDir, fallbackDir)) {
            try {
                IntPtr comp, err;
                int hr = D3DXCreateEffectCompiler(src, (uint)src.Length, m, inc.Ptr, flags, out comp, out err);
                log = System.Text.Encoding.ASCII.GetString(Take(err));
                if (hr < 0) return null;
                IntPtr fx, err2;
                // ID3DXEffectCompiler::CompileEffect: slot 59 (IUnknown 3, ID3DXBaseEffect 54, SetLiteral, GetLiteral).
                hr = Method<CompileEffectFn>(comp, 59)(comp, flags, out fx, out err2);
                log += System.Text.Encoding.ASCII.GetString(Take(err2));
                Method<ReleaseFn>(comp, 2)(comp);
                return hr < 0 ? null : Take(fx);
            } finally {
                foreach (IntPtr p in keep) Marshal.FreeHGlobal(p);
            }
        }
    }
}
"@


# FNV-1a over the source and every file it includes, in the order the phone reads them
# (post_effect.h): the source, then each `#include "name"` found in it, depth first, each file
# once, names resolved in the source's folder then the game root folder.
function Add-Source([UInt64]$h, [string]$dir, [string]$rootDir, [string]$name, [System.Collections.Generic.HashSet[string]]$seen) {
    $path = Join-Path $dir $name
    if (-not (Test-Path -LiteralPath $path -PathType Leaf)) {
        if ($rootDir -ne "" -and $rootDir -ne $dir) {
            $path = Join-Path $rootDir $name
        }
        if (-not (Test-Path -LiteralPath $path -PathType Leaf)) { return $h }
    }
    if (-not $seen.Add($name.ToLowerInvariant())) { return $h }
    $bytes = [System.IO.File]::ReadAllBytes($path)
    $h = [WseFx]::Fnv($h, $bytes)
    $text = [System.Text.Encoding]::ASCII.GetString($bytes)
    foreach ($m in [regex]::Matches($text, '#include\s*"([^"]+)"')) {
        $h = Add-Source $h $dir $rootDir $m.Groups[1].Value $seen
    }
    return $h
}

# The values the game passes as defines become parameters (`wse_postfx_*`, set by the phone).
$valueNames = @("postfxTonemapOp", "postfxParams1", "postfxParams2", "postfxParams3")
$valueDefs = @("(int(wse_postfx_op.x))", "(wse_postfx_p1)", "(wse_postfx_p2)", "(wse_postfx_p3)")
# Shader model 3 for every shader: with the values as parameters the final pass no longer fits
# ps_2_0's 64 instructions (the editor mode moves it to PS_2_X for the same reason). The phone
# runs both models alike; vertex shaders follow, as model 3 pixel shaders take model 3 inputs.
$valueNames += @("ps_2_0", "ps_2_a", "ps_2_b", "PS_2_X", "vs_1_1", "vs_2_0", "vs_2_a")
$valueDefs += @("ps_3_0", "ps_3_0", "ps_3_0", "ps_3_0", "vs_3_0", "vs_3_0", "vs_3_0")

# The settings the game passes: FXAA is 0 when SMAA is on. PS_3 is 1 when the device has
# model 3 pixel shaders (rglRenderer::initPostFxShaders), and 0 in the support check before it
# (rglGraphicsContext::checkLoadingPostEffects), which turns HDR off when that load fails.
$sets = @()
foreach ($ps3 in 0..1) {
    foreach ($pp in 0..3) {
        foreach ($fxaa in 0..3) { $sets += , @($ps3, $fxaa, $pp, 0) }
        foreach ($smaa in 1..3) { $sets += , @($ps3, 0, $pp, $smaa) }
    }
}
# D3DXFX_NOT_CLONEABLE (0x800) | D3DXSHADER_NO_PRESHADER (0x100): fold per-frame expressions into
# the shaders so each compiled post-effect pass is self-contained.
$flags = [uint32](0x800 -bor 0x100)

# The game loads the module's PostFx.fx, else the one in the game folder: every one there is.
$gameDir = (Resolve-Path -LiteralPath $Game).Path
$sources = @(Join-Path $gameDir "PostFx.fx")
$modules = Join-Path $gameDir "Modules"
if (Test-Path -LiteralPath $modules) {
    foreach ($m in Get-ChildItem -LiteralPath $modules -Directory) { $sources += Join-Path $m.FullName "PostFx.fx" }
}
New-Item -ItemType Directory -Force $Out | Out-Null

$total = 0
$old = [Environment]::CurrentDirectory
try {
    foreach ($source in $sources) {
        if (-not (Test-Path -LiteralPath $source -PathType Leaf)) { continue }
        $srcDir = Split-Path -Parent $source
        $seen = New-Object 'System.Collections.Generic.HashSet[string]'
        $base = Add-Source ([UInt64]14695981039346656037) $srcDir $gameDir "PostFx.fx" $seen
        $wrapper = [System.Text.Encoding]::ASCII.GetBytes(
            "float4 wse_postfx_op;`nfloat4 wse_postfx_p1;`nfloat4 wse_postfx_p2;`nfloat4 wse_postfx_p3;`n#include `"PostFx.fx`"`n")
        [Environment]::CurrentDirectory = $srcDir  # where D3DX looks for #include files
        $done = 0
        $firstError = ""
        foreach ($s in $sets) {
            $names = @("PS_3", "FXAA", "POSTPROCESS", "SMAA", "WSE2")
            $vals = @("$($s[0])", "$($s[1])", "$($s[2])", "$($s[3])", "1")
            # The key: then each setting as NAME=VALUE and a newline, sorted by name (ordinal).
            $lines = @()
            for ($i = 0; $i -lt $names.Count; ++$i) { $lines += "$($names[$i])=$($vals[$i])`n" }
            $sorted = [string[]]$lines
            [Array]::Sort($sorted, [StringComparer]::Ordinal)
            $h = $base
            foreach ($l in $sorted) { $h = [WseFx]::Fnv($h, [System.Text.Encoding]::ASCII.GetBytes($l)) }
            $log = ""
            $fx = [WseFx]::Compile($wrapper, ($names + $valueNames), ($vals + $valueDefs), $flags, $srcDir, $gameDir, [ref]$log)
            if ($fx -eq $null) {
                if ($firstError -eq "") {
                    $firstError = "PS_3=$($s[0]) FXAA=$($s[1]) POSTPROCESS=$($s[2]) SMAA=$($s[3]): " +
                        (($log -split "`n" | Where-Object { $_ -match "error" }) -join " ")
                }
                continue
            }
            [System.IO.File]::WriteAllBytes((Join-Path $Out ($h.ToString("x16") + ".fxo")), $fx)
            $done += 1
        }
        Write-Host "Post effects from ${source}: $done of $($sets.Count) settings compiled"
        if ($firstError -ne "") { Write-Host "  first that did not: $firstError" }
        $total += $done
    }
} finally {
    [Environment]::CurrentDirectory = $old
}
if ($total -eq 0) { exit 1 }
