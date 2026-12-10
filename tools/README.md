# Patch tools for MCP Bridge

These tools turned `minecraftmcp-1.0.0.jar` (for 26.2) into `minecraftmcp-1.0.0-26.3.jar` without source code.

| File | Purpose |
|---|---|
| `Chk.java` | Checks that every Minecraft method or field the mod uses exists in a given Minecraft version. Prints only the missing ones. |
| `Patch.java` | Rewrites the two `CommandSourceStack` constructor calls in `McpTools.class` to the 26.3 signatures and verifies the bytecode afterwards. |
| `Ldc.java` | Replaces the string `time query daytime` (removed in 26.3) with `time query day`. |

`Patch.java` and `Ldc.java` are tailored to exactly these changes and abort if the bytecode does not look as expected.

## Requirements

- JDK 21 (to compile, `--release 21`)
- Java 25 (to run, e.g. the JRE from UltimMC)
- ASM 9.10 (`asm`, `asm-tree`, `asm-analysis`) from `C:\Spiele\UltimMC\libraries\org\ow2\asm`
- The Minecraft client jar of the target version, e.g. `C:\Spiele\UltimMC\libraries\com\mojang\minecraft\26.3\minecraft-26.3-client.jar`

## Checking against a new Minecraft version (e.g. 26.4)

In PowerShell, in the `tools` folder:

```powershell
$MC  = "C:\Spiele\UltimMC\libraries\com\mojang\minecraft\26.4\minecraft-26.4-client.jar"
$JDK = "C:\Program Files\Eclipse Adoptium\jdk-21.0.12.101-hotspot\bin"
$J25 = "C:\Spiele\UltimMC\jdk-25.0.4.1+1-jre\bin\java.exe"
$W   = "$env:TEMP\mcpcheck"

# 1. Unpack the mod classes and create the reference list
Remove-Item -Recurse -Force $W -ErrorAction SilentlyContinue; New-Item -ItemType Directory $W | Out-Null
Copy-Item ..\minecraftmcp-1.0.0-26.3.jar "$W\m.zip"; Expand-Archive "$W\m.zip" "$W\jar"   # PowerShell 5.1 only unpacks .zip
& "$JDK\javap.exe" -v (Get-ChildItem "$W\jar\com\lilyan\mcpbridge\*.class").FullName 2>$null |
  Select-String '= (Methodref|InterfaceMethodref|Fieldref) ' |
  ForEach-Object { $_.Line -replace '.*= (\w+)ref .*// (.*)', '$1 $2' -replace '"','' } |
  Where-Object { $_ -match ' (net/minecraft|com/mojang)' } | Sort-Object -Unique | Set-Content "$W\refs.txt" -Encoding ascii

# 2. Check (only the target Minecraft jar on the classpath, no other versions)
& "$JDK\javac.exe" --release 21 -d $W Chk.java
$libs = Get-ChildItem C:\Spiele\UltimMC\libraries -Recurse -Filter *.jar |
  Where-Object { $_.Name -notmatch 'natives' -and $_.FullName -notmatch '\\com\\mojang\\minecraft\\' -and $_.FullName -notmatch 'intermediary' } | ForEach-Object FullName
$env:CLASSPATH = (@($W, $MC) + $libs) -join ';'
& $J25 Chk "$W\refs.txt"
```

If the output ends with just `done`, the new version has every call. Each `MISSING` line is a method that changed. To see its name in the new version, use e.g. `javap -p -cp $MC net.minecraft.commands.CommandSourceStack`.

`Chk` cannot check strings the mod sends to Minecraft as commands (such as `time query daytime`). Those only show up in game.

## Applying the patches

```powershell
$ASM = "C:\Spiele\UltimMC\libraries\org\ow2\asm"
$CP  = "$ASM\asm\9.10.1\asm-9.10.1.jar;$ASM\asm-tree\9.10.1\asm-tree-9.10.1.jar;$ASM\asm-analysis\9.10.1\asm-analysis-9.10.1.jar"
& "$JDK\javac.exe" --release 21 -cp $CP -d $W Patch.java Ldc.java

# From the original 26.2 class:
Copy-Item ..\minecraftmcp-1.0.0.jar "$W\o.zip"; Expand-Archive "$W\o.zip" "$W\orig"
$env:CLASSPATH = $null
& $J25 -cp "$W;$CP" Patch "$W\orig\com\lilyan\mcpbridge\McpTools.class" "$W\McpTools.step1.class"
& $J25 -cp "$W;$CP" Ldc   "$W\McpTools.step1.class" "$W\McpTools.class"
```

Then put `McpTools.class` into the jar under `com/lilyan/mcpbridge/` with `jar uf`, and extend the `"minecraft"` entry in `fabric.mod.json` to the new version.
