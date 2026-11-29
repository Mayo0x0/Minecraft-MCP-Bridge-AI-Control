# Checks that every Minecraft/Mojang member the built mod references exists in the target Minecraft jar (uses tools\Chk.java).
param(
  [string]$ModJar    = (Get-ChildItem "$PSScriptRoot\build\minecraftmcp-*.jar" | Select-Object -First 1).FullName,
  [string]$Jdk       = "$PSScriptRoot\build-tools\jdk-25.0.5.1+2",
  [string]$Libraries = "C:\Spiele\UltimMC\libraries",
  [string]$McVersion = "26.3"
)
$ErrorActionPreference = 'Stop'
$w = Join-Path $PSScriptRoot 'build\check'
Remove-Item -Recurse -Force $w -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force "$w\jar" | Out-Null
Add-Type -AssemblyName System.IO.Compression.FileSystem
[IO.Compression.ZipFile]::ExtractToDirectory($ModJar, "$w\jar")

$classes = (Get-ChildItem "$w\jar\com" -Recurse -Filter *.class).FullName
$ErrorActionPreference = 'Continue'
& "$Jdk\bin\javap.exe" -v $classes 2>$null |
  Select-String '= (Methodref|InterfaceMethodref|Fieldref) ' |
  ForEach-Object { $_.Line -replace '.*= (\w+)ref .*// (.*)', '$1 $2' -replace '"', '' } |
  Where-Object { $_ -match ' (net/minecraft|com/mojang)' } | Sort-Object -Unique | Set-Content "$w\refs.txt" -Encoding ascii
& "$Jdk\bin\javac.exe" -d $w "$PSScriptRoot\tools\Chk.java"

$mc = Join-Path $Libraries "com\mojang\minecraft\$McVersion\minecraft-$McVersion-client.jar"
$libs = Get-ChildItem $Libraries -Recurse -Filter *.jar | Where-Object { $_.Name -notmatch 'natives' -and $_.FullName -notmatch '\\com\\mojang\\minecraft\\' -and $_.FullName -notmatch 'intermediary' } | ForEach-Object FullName
$env:CLASSPATH = (@($w, $mc) + $libs) -join ';'
try { & "$Jdk\bin\java.exe" Chk "$w\refs.txt" } finally { $env:CLASSPATH = $null }
Write-Host ("{0} references checked" -f (Get-Content "$w\refs.txt").Count)
