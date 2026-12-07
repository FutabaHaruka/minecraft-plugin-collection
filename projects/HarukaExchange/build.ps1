#requires -Version 5
<#
    HarukaExchange build script (Windows / PowerShell)

    Compiles against the org.bukkit stub set bundled in .\stubs,
    so no external jars are required.

    Usage:
        powershell -ExecutionPolicy Bypass -File .\build.ps1
        powershell -ExecutionPolicy Bypass -File .\build.ps1 -JavaHome "C:\Program Files\Java\jdk1.8.0_292"
        powershell -ExecutionPolicy Bypass -File .\build.ps1 -RunTests
#>
param(
    [string]$JavaHome = '',
    [string]$Version = '',
    [string]$OutputJar = '',
    [switch]$RunTests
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
    throw 'JDK 8 not found. Set JAVA_HOME or pass -JavaHome <path to JDK>.'
}
if ($Version -and $Version -cnotmatch '^[A-Za-z0-9][A-Za-z0-9._+-]*$') { throw "Invalid version: $Version" }
$javac = Join-Path $JavaHome 'bin\javac.exe'
$jar   = Join-Path $JavaHome 'bin\jar.exe'
$java  = Join-Path $JavaHome 'bin\java.exe'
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
        if (-not (Test-Path $OutDir)) { New-Item -ItemType Directory -Path $OutDir -Force | Out-Null }
        $argfile = Join-Path $BUILD "$Tag-sources.txt"
        [System.IO.File]::WriteAllLines(
            $argfile,
            ($files | ForEach-Object { '"' + ($_ -replace '\\', '/') + '"' }),
            (New-Object System.Text.UTF8Encoding($false))
        )
        $cargs = @("@$argfile", '-source', '8', '-target', '8', '-encoding', 'UTF-8', '-nowarn', '-d', $OutDir)
        if ($Cp) { $cargs = @('-cp', $Cp) + $cargs }
        & $javac @cargs
        if ($LASTEXITCODE -ne 0) { throw "javac failed ($Tag)" }
    }

    Compile-Sources -SrcDir (Join-Path $ROOT 'stubs')            -Cp ''                          -OutDir "$BUILD\stubs"   -Tag 'stubs'
    Compile-Sources -SrcDir (Join-Path $ROOT 'src\main\java')    -Cp "$BUILD\stubs"              -OutDir "$BUILD\classes" -Tag 'main'

    Copy-Item (Join-Path $ROOT 'src\main\resources\*') "$BUILD\classes\" -Recurse -Force

    $descriptor = Join-Path $BUILD 'classes\plugin.yml'
    $metadata = [IO.File]::ReadAllText($descriptor)
    if (-not $Version) {
        $Version = [regex]::Match($metadata, '(?m)^version: ([A-Za-z0-9][A-Za-z0-9._+-]*)\r?$').Groups[1].Value
        if (-not $Version) { throw 'Missing version in plugin.yml' }
    }
    [IO.File]::WriteAllText($descriptor, ($metadata -replace '(?m)^version: [^\r\n]*', "version: $Version"), [Text.UTF8Encoding]::new($false))

    if ($RunTests) {
        $testDir = Join-Path $ROOT 'tests'
        if (Test-Path $testDir) {
            Compile-Sources -SrcDir $testDir -Cp "$BUILD\stubs;$BUILD\classes" -OutDir "$BUILD\tests" -Tag 'tests'
            $testCp = "$BUILD\stubs;$BUILD\classes;$BUILD\tests"
            $mainClass = (Get-ChildItem $testDir -Filter '*.java' |
                          Where-Object { (Get-Content $_.FullName -Raw) -match 'static void main' } |
                          Select-Object -First 1)
            if ($mainClass) {
                $fqcn = ($mainClass.BaseName)
                Write-Host "test: running $fqcn"
                & $java -cp $testCp $fqcn
                if ($LASTEXITCODE -ne 0) { throw 'tests failed' }
                Write-Host 'test: PASSED'
            }
        }
    }

    $mf = "Manifest-Version: 1.0`r`nImplementation-Title: HarukaExchange`r`nImplementation-Version: $Version`r`n`r`n"
    [System.IO.File]::WriteAllText("$BUILD\MANIFEST.MF", $mf, (New-Object System.Text.ASCIIEncoding))

    if ($OutputJar) {
        $outJar = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutputJar)
    } else {
        $outJar = Join-Path $ROOT "HarukaExchange-$Version.jar"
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
