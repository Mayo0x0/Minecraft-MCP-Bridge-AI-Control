# Builds the MCP Bridge mod with plain javac against a local Minecraft/Fabric install (no Gradle).
# Output: build\minecraftmcp-<version>.jar
param(
  [string]$Jdk          = "$PSScriptRoot\build-tools\jdk-25.0.5.1+2",
  [string]$Libraries    = "C:\Spiele\UltimMC\libraries",
  [string]$McVersion    = "26.3",
  [string]$LoaderVer    = "0.20.1",
  [string]$FabricApiJar = "C:\Spiele\UltimMC\instances\26.3\.minecraft\mods\fabric-api-0.167.0-26.3.jar"
)
$ErrorActionPreference = 'Stop'
$build = Join-Path $PSScriptRoot 'build'
$deps  = Join-Path $build 'deps'
$cls   = Join-Path $build 'classes'
Remove-Item -Recurse -Force $build -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force $deps, $cls | Out-Null

# Fabric API ships its modules as nested jars; javac needs them unpacked.
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [IO.Compression.ZipFile]::OpenRead($FabricApiJar)
try {
  foreach ($e in $zip.Entries) {
    if ($e.FullName -match '^META-INF/jars/fabric-.*\.jar$') {
      [IO.Compression.ZipFileExtensions]::ExtractToFile($e, (Join-Path $deps $e.Name), $true)
    }
  }
} finally { $zip.Dispose() }

$mcJar = Join-Path $Libraries "com\mojang\minecraft\$McVersion\minecraft-$McVersion-client.jar"
$libs = Get-ChildItem $Libraries -Recurse -Filter *.jar | Where-Object {
  $_.Name -notmatch 'natives' -and
  $_.FullName -notmatch '\\com\\mojang\\minecraft\\' -and
  $_.FullName -notmatch 'intermediary' -and
  ($_.FullName -notmatch '\\net\\fabricmc\\fabric-loader\\' -or $_.FullName -match "\\$LoaderVer\\")
} | ForEach-Object FullName
$cp = (@($mcJar) + (Get-ChildItem $deps -Filter *.jar | ForEach-Object FullName) + $libs) -join ';'

$sources = Get-ChildItem "$PSScriptRoot\src\main\java" -Recurse -Filter *.java | ForEach-Object FullName
$argFile = Join-Path $build 'javac.args'
# javac @argfile: quote every path, forward slashes avoid escaping backslashes
$lines = @('-encoding', 'UTF-8', '--release', '25', '-nowarn', '-d', "`"$($cls -replace '\\','/')`"", '-cp', "`"$($cp -replace '\\','/')`"") + ($sources | ForEach-Object { "`"$($_ -replace '\\','/')`"" })
[IO.File]::WriteAllLines($argFile, $lines)
$ErrorActionPreference = 'Continue'  # PS 5.1 turns javac's stderr notes into terminating errors otherwise
& "$Jdk\bin\javac.exe" "@$argFile"
if ($LASTEXITCODE -ne 0) { throw "javac failed" }

$version = (Get-Content "$PSScriptRoot\src\main\resources\fabric.mod.json" -Raw | ConvertFrom-Json).version
$out = Join-Path $build "minecraftmcp-$version.jar"
& "$Jdk\bin\jar.exe" --create --file $out -C $cls . -C "$PSScriptRoot\src\main\resources" .
if ($LASTEXITCODE -ne 0) { throw "jar failed" }
Write-Host "Built $out"
