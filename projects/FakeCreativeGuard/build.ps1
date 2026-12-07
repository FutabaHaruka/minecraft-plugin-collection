#requires -Version 5
<#
    FakeCreativeGuard build script (Windows / PowerShell)

    Compiles the plugin against Spigot API 1.12.2 and ProtocolLib 4.8.0.
    Pinned dependencies are downloaded into .\libs on first use.
    Set SPIGOT_JAR and PROTOCOLLIB_JAR to use local copies.

    Usage:
        powershell -ExecutionPolicy Bypass -File .\build.ps1
        powershell -ExecutionPolicy Bypass -File .\build.ps1 -JavaHome "C:\Program Files\Java\jdk1.8.0_292"
#>
param(
    [string]$JavaHome = '',
    [string]$Version = '',
    [string]$OutputJar = ''
)

$ErrorActionPreference = 'Stop'
$ROOT = $PSScriptRoot
$LIBS = Join-Path $ROOT 'libs'
$buildRoot = Join-Path $ROOT 'build-offline'

# --- resolve JDK -----------------------------------------------------------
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
Write-Host "JDK : $JavaHome"

$BUILD = Join-Path $buildRoot ([Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $BUILD -Force | Out-Null
try {
    # --- dependencies ----------------------------------------------------------
    $deps = @(
        @{ Name = 'spigot-api-1.12.2.jar'
           Path = $env:SPIGOT_JAR
           Url = 'https://hub.spigotmc.org/nexus/content/repositories/snapshots/org/spigotmc/spigot-api/1.12.2-R0.1-SNAPSHOT/spigot-api-1.12.2-R0.1-20180712.012057-156.jar'
           Sha256 = '22ca0ff290aa2d3066348d623e9c8998e58a49f2fee91bc06e3de96b2544e909' },
        @{ Name = 'ProtocolLib-4.8.0.jar'
           Path = $env:PROTOCOLLIB_JAR
           Url = 'https://github.com/dmulloy2/ProtocolLib/releases/download/4.8.0/ProtocolLib.jar'
           Sha256 = '95d73b881b5184bbc9629b8b1a6828f0996b754bcaa37197f2d478031cce1683' }
    )
    $paths = foreach ($dependency in $deps) {
        $target = if ($dependency.Path) { $dependency.Path } else { Join-Path $LIBS $dependency.Name }
        if (Test-Path -LiteralPath $target -PathType Leaf) {
            $file = $target
        } elseif ($dependency.Path) {
            throw "Dependency JAR not found: $target"
        } else {
            $file = Join-Path $BUILD $dependency.Name
            Write-Host "Downloading $($dependency.Name)"
            if (Get-Command curl.exe -ErrorAction SilentlyContinue) {
                & curl.exe --fail --silent --show-error --location --retry 3 --connect-timeout 20 --max-time 120 --output $file $dependency.Url
                if ($LASTEXITCODE -ne 0) { throw "Download failed: $($dependency.Name)" }
            } else {
                Invoke-WebRequest -Uri $dependency.Url -OutFile $file -UseBasicParsing -TimeoutSec 120
            }
        }
        if ((Get-FileHash -LiteralPath $file -Algorithm SHA256).Hash -ne $dependency.Sha256) {
            throw "SHA-256 mismatch: $file"
        }
        if ($file -ne $target) {
            New-Item -ItemType Directory -Path $LIBS -Force | Out-Null
            Move-Item -LiteralPath $file -Destination $target -Force
        }
        (Resolve-Path -LiteralPath $target).ProviderPath
    }
    $cp = $paths -join ';'

    # --- compile ---------------------------------------------------------------
    New-Item -ItemType Directory -Path "$BUILD\classes" -Force | Out-Null

    $files = @(Get-ChildItem (Join-Path $ROOT 'src\main\java') -Recurse -Filter '*.java' |
               Select-Object -ExpandProperty FullName)
    if ($files.Count -eq 0) { throw 'No Java sources found under src\main\java' }

    $argfile = Join-Path $BUILD 'sources.txt'
    [System.IO.File]::WriteAllLines(
        $argfile,
        ($files | ForEach-Object { '"' + ($_ -replace '\\', '/') + '"' }),
        (New-Object System.Text.UTF8Encoding($false))
    )

    Write-Host "compile: $($files.Count) files"
    & $javac "@$argfile" -source 8 -target 8 -encoding UTF-8 -nowarn -cp $cp -d "$BUILD\classes"
    if ($LASTEXITCODE -ne 0) { throw 'javac failed' }

    Copy-Item (Join-Path $ROOT 'src\main\resources\*') "$BUILD\classes\" -Recurse -Force

    $descriptor = Join-Path $BUILD 'classes\plugin.yml'
    $metadata = [IO.File]::ReadAllText($descriptor)
    if (-not $Version) {
        $Version = [regex]::Match($metadata, '(?m)^version: ([A-Za-z0-9][A-Za-z0-9._+-]*)\r?$').Groups[1].Value
        if (-not $Version) { throw 'Missing version in plugin.yml' }
    }
    [IO.File]::WriteAllText($descriptor, ($metadata -replace '(?m)^version: [^\r\n]*', "version: $Version"), [Text.UTF8Encoding]::new($false))

    $mf = "Manifest-Version: 1.0`r`nImplementation-Title: FakeCreativeGuard`r`nImplementation-Version: $Version`r`n`r`n"
    [System.IO.File]::WriteAllText("$BUILD\MANIFEST.MF", $mf, (New-Object System.Text.ASCIIEncoding))

    if ($OutputJar) {
        $outJar = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutputJar)
    } else {
        $outJar = Join-Path $ROOT "FakeCreativeGuard-$Version.jar"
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
