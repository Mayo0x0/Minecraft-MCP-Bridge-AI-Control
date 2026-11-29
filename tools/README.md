# Patch-Tools für MCP Bridge

Mit diesen Tools wurde `minecraftmcp-1.0.0.jar` (für 26.2) zu `minecraftmcp-1.0.0-26.3.jar` angepasst, ohne Quellcode.

| Datei | Zweck |
|---|---|
| `Chk.java` | Prüft, ob jede Minecraft-Methode bzw. jedes Feld, das der Mod benutzt, in einer Minecraft-Version existiert. Gibt nur fehlende aus. |
| `Patch.java` | Schreibt die zwei `CommandSourceStack`-Konstruktoraufrufe in `McpTools.class` auf die 26.3-Signaturen um und prüft den Bytecode danach. |
| `Ldc.java` | Ersetzt den String `time query daytime` (in 26.3 entfernt) durch `time query day`. |

`Patch.java` und `Ldc.java` sind auf genau diese Änderungen zugeschnitten und brechen ab, wenn der Bytecode nicht so aussieht wie erwartet.

## Voraussetzungen

- JDK 21 (zum Kompilieren, `--release 21`)
- Java 25 (zum Ausführen, z. B. die JRE von UltimMC)
- ASM 9.10 (`asm`, `asm-tree`, `asm-analysis`) aus `C:\Spiele\UltimMC\libraries\org\ow2\asm`
- Das Minecraft-Client-Jar der Zielversion, z. B. `C:\Spiele\UltimMC\libraries\com\mojang\minecraft\26.3\minecraft-26.3-client.jar`

## Prüfen gegen eine neue Minecraft-Version (z. B. 26.4)

In PowerShell, im Ordner `tools`:

```powershell
$MC  = "C:\Spiele\UltimMC\libraries\com\mojang\minecraft\26.4\minecraft-26.4-client.jar"
$JDK = "C:\Program Files\Eclipse Adoptium\jdk-21.0.12.101-hotspot\bin"
$J25 = "C:\Spiele\UltimMC\jdk-25.0.4.1+1-jre\bin\java.exe"
$W   = "$env:TEMP\mcpcheck"

# 1. Mod-Klassen entpacken und Referenzliste erzeugen
Remove-Item -Recurse -Force $W -ErrorAction SilentlyContinue; New-Item -ItemType Directory $W | Out-Null
Copy-Item ..\minecraftmcp-1.0.0-26.3.jar "$W\m.zip"; Expand-Archive "$W\m.zip" "$W\jar"   # PowerShell 5.1 entpackt nur .zip
& "$JDK\javap.exe" -v (Get-ChildItem "$W\jar\com\lilyan\mcpbridge\*.class").FullName 2>$null |
  Select-String '= (Methodref|InterfaceMethodref|Fieldref) ' |
  ForEach-Object { $_.Line -replace '.*= (\w+)ref .*// (.*)', '$1 $2' -replace '"','' } |
  Where-Object { $_ -match ' (net/minecraft|com/mojang)' } | Sort-Object -Unique | Set-Content "$W\refs.txt" -Encoding ascii

# 2. Prüfen (nur das Ziel-Jar von Minecraft auf den Classpath, keine anderen Versionen)
& "$JDK\javac.exe" --release 21 -d $W Chk.java
$libs = Get-ChildItem C:\Spiele\UltimMC\libraries -Recurse -Filter *.jar |
  Where-Object { $_.Name -notmatch 'natives' -and $_.FullName -notmatch '\\com\\mojang\\minecraft\\' -and $_.FullName -notmatch 'intermediary' } | ForEach-Object FullName
$env:CLASSPATH = (@($W, $MC) + $libs) -join ';'
& $J25 Chk "$W\refs.txt"
```

Steht am Ende nur `done`, findet die neue Version alle Aufrufe. Jede `MISSING`-Zeile ist eine Methode, die geändert wurde. Wie sie in der neuen Version heißt, zeigt z. B. `javap -p -cp $MC net.minecraft.commands.CommandSourceStack`.

Strings, die der Mod als Befehl an Minecraft schickt (wie `time query daytime`), kann `Chk` nicht prüfen. Die fallen erst im Spiel auf.

## Patches anwenden

```powershell
$ASM = "C:\Spiele\UltimMC\libraries\org\ow2\asm"
$CP  = "$ASM\asm\9.10.1\asm-9.10.1.jar;$ASM\asm-tree\9.10.1\asm-tree-9.10.1.jar;$ASM\asm-analysis\9.10.1\asm-analysis-9.10.1.jar"
& "$JDK\javac.exe" --release 21 -cp $CP -d $W Patch.java Ldc.java

# Aus der 26.2-Originalklasse:
Copy-Item ..\minecraftmcp-1.0.0.jar "$W\o.zip"; Expand-Archive "$W\o.zip" "$W\orig"
$env:CLASSPATH = $null
& $J25 -cp "$W;$CP" Patch "$W\orig\com\lilyan\mcpbridge\McpTools.class" "$W\McpTools.step1.class"
& $J25 -cp "$W;$CP" Ldc   "$W\McpTools.step1.class" "$W\McpTools.class"
```

Danach `McpTools.class` mit `jar uf` unter `com/lilyan/mcpbridge/` ins Jar legen. Außerdem in `fabric.mod.json` den Eintrag `"minecraft"` auf die neue Version erweitern.
