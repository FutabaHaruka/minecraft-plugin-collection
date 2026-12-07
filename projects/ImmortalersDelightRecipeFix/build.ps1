#requires -Version 5
<#
    ImmortalersDelightRecipeFix build script (Windows / PowerShell)

    Forge 1.20.1 mod. Requires JDK 17 or newer (the code uses
    pattern matching for instanceof, so JDK 8 will NOT work).

    Usage:
        powershell -ExecutionPolicy Bypass -File .\build.ps1
        powershell -ExecutionPolicy Bypass -File .\build.ps1 -JavaHome "C:\Program Files\Java\jdk-17"
#>
param(
    [string]$JavaHome = '',
    [string]$Version = '',
    [string]$OutputJar = ''
)

$ErrorActionPreference = 'Stop'
$ROOT  = $PSScriptRoot
$buildRoot = Join-Path $ROOT 'build-offline'

if (-not $JavaHome) { $JavaHome = $env:JAVA_HOME }
if (-not $JavaHome) {
    $javaCompiler = Get-Command javac.exe -ErrorAction SilentlyContinue
    if ($javaCompiler) { $JavaHome = Split-Path (Split-Path $javaCompiler.Source) }
}
if (-not $JavaHome -or -not (Test-Path -LiteralPath (Join-Path $JavaHome 'bin\javac.exe'))) {
    throw 'JDK 17+ not found. Set JAVA_HOME or pass -JavaHome <path to JDK>.'
}
if ($Version -and $Version -cnotmatch '^[A-Za-z0-9][A-Za-z0-9._+-]*$') { throw "Invalid version: $Version" }
$javac = Join-Path $JavaHome 'bin\javac.exe'
$jar   = Join-Path $JavaHome 'bin\jar.exe'
Write-Host "JDK : $JavaHome"

$BUILD = Join-Path $buildRoot ([Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $BUILD -Force | Out-Null
try {
    New-Item -ItemType Directory -Path "$BUILD\stubs", "$BUILD\classes" -Force | Out-Null

    function Compile-Sources {
        param([string]$SrcDir, [string]$Cp, [string]$OutDir, [string]$Tag)
        $files = @(Get-ChildItem $SrcDir -Recurse -Filter '*.java' | Select-Object -ExpandProperty FullName)
        if ($files.Count -eq 0) { Write-Host "  [$Tag] skip"; return }
        Write-Host "  [$Tag] $($files.Count) files"
        $argfile = Join-Path $BUILD "$Tag-sources.txt"
        [System.IO.File]::WriteAllLines(
            $argfile,
            ($files | ForEach-Object { '"' + ($_ -replace '\\', '/') + '"' }),
            (New-Object System.Text.UTF8Encoding($false))
        )
        $cargs = @("@$argfile", '--release', '17', '-encoding', 'UTF-8', '-nowarn', '-d', $OutDir)
        if ($Cp) { $cargs = @('-cp', $Cp) + $cargs }
        & $javac @cargs
        if ($LASTEXITCODE -ne 0) { throw "javac failed ($Tag)" }
    }

    Compile-Sources -SrcDir (Join-Path $ROOT 'stubs')         -Cp ''             -OutDir "$BUILD\stubs"   -Tag 'stubs'
    Compile-Sources -SrcDir (Join-Path $ROOT 'src\main\java') -Cp "$BUILD\stubs" -OutDir "$BUILD\classes" -Tag 'main'

    Copy-Item (Join-Path $ROOT 'src\main\resources\*') "$BUILD\classes\" -Recurse -Force

    $descriptor = Join-Path $BUILD 'classes\META-INF\mods.toml'
    $metadata = [IO.File]::ReadAllText($descriptor)
    if (-not $Version) {
        $Version = [regex]::Match($metadata, '(?m)^version="([A-Za-z0-9][A-Za-z0-9._+-]*)"\r?$').Groups[1].Value
        if (-not $Version) { throw 'Missing version in mods.toml' }
    }
    [IO.File]::WriteAllText($descriptor, ($metadata -replace '(?m)^version="[^"\r\n]+"', ('version="' + $Version + '"')), [Text.UTF8Encoding]::new($false))
    $manifest = [IO.File]::ReadAllText((Join-Path $ROOT 'MANIFEST.MF'))
    [IO.File]::WriteAllText("$BUILD\MANIFEST.MF", ($manifest -replace '(?m)^Implementation-Version: [^\r\n]*', "Implementation-Version: $Version"), [Text.Encoding]::ASCII)

    if ($OutputJar) {
        $outJar = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutputJar)
    } else {
        $outJar = Join-Path $ROOT "immortalers_delight_recipe_fix-1.20.1-forge-$Version.jar"
    }
    if (Test-Path -LiteralPath $outJar -PathType Container) { throw "Output is a directory: $outJar" }
    New-Item -ItemType Directory -Path (Split-Path -Parent $outJar) -Force | Out-Null
    $stagedJar = Join-Path $BUILD 'plugin.jar'
    & $jar cfm $stagedJar "$BUILD\MANIFEST.MF" -C "$BUILD\classes" .
    if ($LASTEXITCODE -ne 0) { throw 'jar failed' }
    Move-Item -LiteralPath $stagedJar -Destination $outJar -Force
    Write-Host "BUILT: $outJar"
} finally {
    Remove-Item -LiteralPath $BUILD -Recurse -Force
}
