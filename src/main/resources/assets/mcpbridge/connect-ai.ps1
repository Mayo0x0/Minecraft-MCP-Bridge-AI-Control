<#
.SYNOPSIS
  Connects Minecraft MCP Bridge to your AI (needed ONCE).

.DESCRIPTION
  Adds (or removes) a single entry named "minecraft" in the configuration of the chosen AI.
  - Nothing else is changed, and a backup (.mcpbridge.bak) is created before the first change.
  - After that the connection is automatic every time the game runs.
  - Minecraft (with the mod) must have been started at least once so the token exists.
  - Config files are found automatically, even in unusual folders
    (Microsoft Store install, renamed data folder, etc.).
  - If the mod runs with "https": true, the mod's self-signed certificate is trusted for the connection.

.PARAMETER Ai
  claude-desktop | claude-code | codex | cursor | vscode | windsurf | gemini | other
  (without this parameter a menu is shown)

.PARAMETER GameDir
  Minecraft folder (default: %APPDATA%\.minecraft). Change it for Prism, CurseForge, UltimMC, etc.

.PARAMETER ConfigPath
  (Optional) Exact path of the AI's config file, to skip auto-detection.

.PARAMETER Remove
  Removes the connection from the chosen AI.

.EXAMPLE
  powershell -ExecutionPolicy Bypass -File connect-ai.ps1 -Ai claude-desktop
  powershell -ExecutionPolicy Bypass -File connect-ai.ps1 -Ai cursor -Remove
#>
param(
  [string]$Ai = "",
  [string]$GameDir = "$env:APPDATA\.minecraft",
  [string]$ConfigPath = "",
  [switch]$Remove
)

$ErrorActionPreference = 'Stop'
$Name = 'minecraft'
$script:okCount = 0
$script:koCount = 0

function Info($m) { Write-Host $m -ForegroundColor Cyan }
function Ok($m)   { Write-Host "OK  $m" -ForegroundColor Green }
function Warn($m) { Write-Host "WARNING  $m" -ForegroundColor Yellow }
function Fail($m) { Write-Host "ERROR  $m" -ForegroundColor Red; exit 1 }

# ---------- 1. Read the mod config ----------
$cfgFile = Join-Path $GameDir 'config\mcpbridge.json'
if (-not (Test-Path $cfgFile)) {
  Fail "Mod config not found: $cfgFile`n    -> Start Minecraft once with the mod installed, then run this command again.`n    -> If your Minecraft is somewhere else (Prism, CurseForge, UltimMC...), add: -GameDir `"C:\path\to\minecraft\folder`""
}
try { $cfg = Get-Content $cfgFile -Raw | ConvertFrom-Json } catch { Fail "mcpbridge.json is unreadable: $($_.Exception.Message)" }
$token = [string]$cfg.token
$port  = if ($cfg.port) { [int]$cfg.port } else { 25876 }
$bind  = if ($cfg.bind -and $cfg.bind -ne '0.0.0.0') { [string]$cfg.bind } else { '127.0.0.1' }
$https = [bool]$cfg.https
if ($token.Length -lt 16) { Fail "Invalid token in $cfgFile (start Minecraft again to generate one)." }
$scheme = if ($https) { 'https' } else { 'http' }
$url = "${scheme}://${bind}:${port}/mcp"
$bearer = "Bearer $token"
$home_ = $env:USERPROFILE
$certFile = Join-Path $GameDir 'config\mcpbridge\mcpbridge-cert.pem'
if ($https -and -not $Remove -and -not (Test-Path $certFile)) {
  Fail "HTTPS is enabled but the certificate is missing: $certFile`n    -> Start Minecraft once with `"https`": true so the mod creates it."
}

# ---------- 2. Safe JSON writing (throws if the file is invalid: then it is left untouched) ----------
function Set-JsonEntry([string]$path, [string]$rootKey, $entry) {
  $dir = Split-Path $path -Parent
  if (-not (Test-Path $dir)) { New-Item -ItemType Directory -Force $dir | Out-Null }
  $obj = $null
  if (Test-Path $path) {
    $raw = Get-Content $path -Raw
    if ($raw -and $raw.Trim().Length -gt 0) {
      try { $obj = $raw | ConvertFrom-Json } catch { throw "not valid JSON, leaving it untouched ($($_.Exception.Message))" }
    }
    $bak = "$path.mcpbridge.bak"
    if (-not (Test-Path $bak)) { Copy-Item $path $bak; Info "Backup: $bak" }
  }
  if ($null -eq $obj) { $obj = [pscustomobject]@{} }
  if (-not ($obj.PSObject.Properties.Name -contains $rootKey)) {
    $obj | Add-Member -NotePropertyName $rootKey -NotePropertyValue ([pscustomobject]@{})
  }
  $servers = $obj.$rootKey
  if ($Remove) {
    if ($servers.PSObject.Properties.Name -contains $Name) { $servers.PSObject.Properties.Remove($Name) }
  } else {
    $servers | Add-Member -NotePropertyName $Name -NotePropertyValue $entry -Force
  }
  $json = $obj | ConvertTo-Json -Depth 20
  [System.IO.File]::WriteAllText($path, $json, (New-Object System.Text.UTF8Encoding($false)))
}

function Apply-Json([string]$path, [string]$rootKey, $entry) {
  try { Set-JsonEntry $path $rootKey $entry; Ok "File updated: $path"; $script:okCount++ }
  catch { Warn "Failed on $path : $($_.Exception.Message)"; $script:koCount++ }
}

# ---------- 3. TOML writing (Codex): only the [mcp_servers.minecraft] block ----------
function Apply-Codex([string]$path) {
  try {
    $dir = Split-Path $path -Parent
    if (-not (Test-Path $dir)) { New-Item -ItemType Directory -Force $dir | Out-Null }
    $lines = @()
    if (Test-Path $path) {
      $lines = @(Get-Content $path)
      $bak = "$path.mcpbridge.bak"
      if (-not (Test-Path $bak)) { Copy-Item $path $bak; Info "Backup: $bak" }
    }
    $out = New-Object System.Collections.Generic.List[string]
    $skip = $false
    foreach ($l in $lines) {
      if ($l -match '^\s*\[') { $skip = ($l -match '^\s*\[mcp_servers\.("?)minecraft\1(\.|\])') }
      if (-not $skip) { $out.Add($l) }
    }
    while ($out.Count -gt 0 -and $out[$out.Count - 1].Trim() -eq '') { $out.RemoveAt($out.Count - 1) }
    if (-not $Remove) {
      if ($out.Count -gt 0) { $out.Add('') }
      $out.Add('[mcp_servers.minecraft]')
      $out.Add('url = "' + $url + '"')
      $out.Add('http_headers = { "Authorization" = "' + $bearer + '" }')
    }
    [System.IO.File]::WriteAllText($path, (($out -join "`r`n") + "`r`n"), (New-Object System.Text.UTF8Encoding($false)))
    Ok "File updated: $path"; $script:okCount++
  } catch { Warn "Failed on $path : $($_.Exception.Message)"; $script:koCount++ }
}

# ---------- 4. HTTPS: make Node-based AIs trust the mod's self-signed certificate ----------
function Trust-CertForNode {
  if (-not $https -or $Remove) { return }
  $current = [Environment]::GetEnvironmentVariable('NODE_EXTRA_CA_CERTS', 'User')
  if (-not $current) {
    [Environment]::SetEnvironmentVariable('NODE_EXTRA_CA_CERTS', $certFile, 'User')
    Ok "User environment variable NODE_EXTRA_CA_CERTS set to $certFile (restart the AI app so it picks it up)."
  } elseif ($current -ieq $certFile) {
    Ok "NODE_EXTRA_CA_CERTS already points to the mod certificate."
  } else {
    Warn "NODE_EXTRA_CA_CERTS already points to another file ($current); it was NOT changed."
    Warn "Append the content of $certFile to that file, otherwise HTTPS connections to the mod will be rejected."
  }
}

function Show-CertHint {
  if (-not $https -or $Remove) { return }
  Info "HTTPS uses a self-signed certificate: $certFile"
  Info "If this AI rejects the connection, make it trust that certificate (Node-based apps: NODE_EXTRA_CA_CERTS)."
}

# ---------- 5. Find files by NAME (fast, bounded, independent of folder names) ----------
# Breadth-first search with safeguards: max depth, max time, cache folders skipped.
function Find-ConfigFiles([string]$fileName, [string[]]$roots, [int]$maxDepth, [double]$budgetSec, [bool]$hintOnly) {
  $found = New-Object System.Collections.Generic.List[string]
  $sw = [System.Diagnostics.Stopwatch]::StartNew()
  $junk = '^(Cache|Code Cache|GPUCache|DawnGraphiteCache|DawnWebGPUCache|GraphiteDawnCache|GrShaderCache|GPUPersistentCache|IndexedDB|Local Storage|Session Storage|Service Worker|blob_storage|Crashpad|CrashDumps|node_modules|\.git|Temp|TempState|AC|INetCache|D3DSCache|Microsoft|Google|Mozilla|NVIDIA|Programs)$'
  $hint = 'claude|anthropic'
  foreach ($root in $roots) {
    if (-not $root -or -not (Test-Path $root)) { continue }
    $q = New-Object System.Collections.Generic.Queue[object]
    $q.Enqueue(@($root, 0, $false))
    while ($q.Count -gt 0 -and $sw.Elapsed.TotalSeconds -lt $budgetSec) {
      $it = $q.Dequeue(); $dir = [string]$it[0]; $d = [int]$it[1]; $inHint = [bool]$it[2]
      $cand = [System.IO.Path]::Combine($dir, $fileName)
      if ([System.IO.File]::Exists($cand)) { $found.Add($cand) }
      if ($d -ge $maxDepth) { continue }
      try { $subs = [System.IO.Directory]::EnumerateDirectories($dir) } catch { continue }
      foreach ($s in $subs) {
        $leaf = [System.IO.Path]::GetFileName($s)
        if ($leaf -match $junk) { continue }
        $h = $inHint -or ($leaf -match $hint)
        # fast mode: below the first level only descend into folders whose name suggests Claude/Anthropic
        if ($hintOnly -and $d -ge 1 -and -not $h) { continue }
        $q.Enqueue(@($s, ($d + 1), $h))
      }
    }
  }
  return $found
}

function Get-ClaudeDesktopConfigs {
  $name = 'claude_desktop_config.json'
  $all = New-Object System.Collections.Generic.List[string]

  # a) usual location
  $all.Add((Join-Path $env:APPDATA "Claude\$name"))
  # b) Microsoft Store / MSIX version: ask Windows for the exact package name
  try {
    foreach ($pk in (Get-AppxPackage -Name '*Claude*' -ErrorAction Stop)) {
      $all.Add((Join-Path $env:LOCALAPPDATA "Packages\$($pk.PackageFamilyName)\LocalCache\Roaming\Claude\$name"))
      $all.Add((Join-Path $env:LOCALAPPDATA "Packages\$($pk.PackageFamilyName)\LocalCache\Local\Claude\$name"))
    }
  } catch { }
  # c) fast search by file name (folders that suggest Claude/Anthropic)
  foreach ($f in (Find-ConfigFiles $name @($env:LOCALAPPDATA, $env:APPDATA) 7 5 $true)) { $all.Add($f) }

  $res = @(); $seen = @{}
  foreach ($p in $all) {
    if ((Test-Path $p) -and -not $seen.ContainsKey($p.ToLower()) -and ($p -notmatch '\.(bak|old|tmp)$')) { $seen[$p.ToLower()] = $true; $res += $p }
  }
  # d) nothing found? wide search (all folders, slower)
  if ($res.Count -eq 0) {
    Info "Searching deeper for the Claude Desktop config file (a few seconds)..."
    foreach ($f in (Find-ConfigFiles $name @($env:LOCALAPPDATA, $env:APPDATA, $env:USERPROFILE) 6 15 $false)) {
      if (-not $seen.ContainsKey($f.ToLower()) -and ($f -notmatch '\.(bak|old|tmp)$')) { $seen[$f.ToLower()] = $true; $res += $f }
    }
  }
  # most recently used first (that is the "live" file)
  return @($res | Sort-Object { (Get-Item $_).LastWriteTime } -Descending)
}

function Get-ClaudeDesktopProcess {
  Get-Process -Name 'claude' -ErrorAction SilentlyContinue |
    Where-Object { $_.Path -and ($_.Path -match 'WindowsApps\\.*Claude|AnthropicClaude|\\Programs\\Claude\\') } |
    Select-Object -First 1
}

# ---------- 6. Supported AIs ----------
$targets = [ordered]@{
  'claude-desktop' = 'Claude Desktop (Windows app, including the Microsoft Store version)'
  'claude-code'    = 'Claude Code (terminal)'
  'codex'          = 'OpenAI Codex (CLI / extension)'
  'cursor'         = 'Cursor'
  'vscode'         = 'VS Code (GitHub Copilot / agent)'
  'windsurf'       = 'Windsurf'
  'gemini'         = 'Gemini CLI'
  'other'          = 'Other AI: just show the address and token'
}

if (-not $Ai) {
  Write-Host ""
  Info "Which AI do you want to connect?"
  $keys = @($targets.Keys)
  for ($i = 0; $i -lt $keys.Count; $i++) { Write-Host ("  {0}) {1}" -f ($i + 1), $targets[$keys[$i]]) }
  $n = Read-Host "Number"
  if ($n -notmatch '^\d+$' -or [int]$n -lt 1 -or [int]$n -gt $keys.Count) { Fail "Invalid choice." }
  $Ai = $keys[[int]$n - 1]
}
$Ai = $Ai.ToLower()
if (-not $targets.Contains($Ai)) { Fail "Unknown AI: '$Ai'. Possible choices: $($targets.Keys -join ', ')" }

Write-Host ""
$verb = if ($Remove) { "Removing" } else { "Connecting" }
Info "$verb $($targets[$Ai]) ..."

switch ($Ai) {

  'claude-desktop' {
    if (-not $Remove) {
      if (-not (Get-Command npx -ErrorAction SilentlyContinue)) {
        Warn "Node.js (npx) was not found. Claude Desktop needs it to connect to Minecraft."
        Warn "Install it (LTS version): https://nodejs.org then run this command again."
        exit 1
      }
    }
    if (Get-ClaudeDesktopProcess) {
      Warn "Claude Desktop is open. Quit it COMPLETELY (icon next to the clock > Quit), otherwise it may overwrite the change."
      [void](Read-Host "Press Enter when done")
    }
    if ($ConfigPath) { $files = @($ConfigPath) } else { $files = @(Get-ClaudeDesktopConfigs) }
    if ($files.Count -eq 0) {
      $files = @((Join-Path $env:APPDATA 'Claude\claude_desktop_config.json'))
      Warn "No Claude Desktop config file found: creating $($files[0])."
      Warn "If Claude Desktop does not show 'minecraft': open Claude Desktop > Settings > Developer > Edit Config, note the file path, then run again with -ConfigPath `"path`"."
    } else {
      Info "Claude Desktop config file(s) found: $($files.Count)"
    }
    $mcpArgs = @('-y', 'mcp-remote', $url)
    if (-not $https) { $mcpArgs += '--allow-http' }
    $mcpArgs += @('--header', 'Authorization:${MCP_AUTH}')
    $envBlock = [ordered]@{ MCP_AUTH = $bearer }
    # mcp-remote is a Node process: point it at the mod's certificate
    if ($https) { $envBlock['NODE_EXTRA_CA_CERTS'] = $certFile }
    $entry = [pscustomobject]@{
      command = 'npx'
      args    = $mcpArgs
      env     = [pscustomobject]$envBlock
    }
    foreach ($f in $files) { Apply-Json $f 'mcpServers' $entry }
    Info "Reopen Claude Desktop: 'minecraft' shows up in Settings > Developer (server 'running')."
  }

  'claude-code' {
    $cc = Get-Command claude -ErrorAction SilentlyContinue | Where-Object { $_.CommandType -eq 'Application' -or $_.CommandType -eq 'ExternalScript' } | Select-Object -First 1
    if ($cc) {
      & claude mcp remove $Name --scope user 2>$null | Out-Null
      if (-not $Remove) {
        & claude mcp add --transport http --scope user $Name $url --header "Authorization: $bearer" | Out-Null
        if ($LASTEXITCODE -ne 0) { Fail "'claude mcp add' failed." }
      }
      Ok "Claude Code configured with its official command."; $script:okCount++
    } else {
      $path = if ($ConfigPath) { $ConfigPath } else { Join-Path $home_ '.claude.json' }
      if (-not (Test-Path $path)) { Fail "Claude Code is not installed ('claude' command and $path not found)." }
      $entry = [pscustomobject]@{ type = 'http'; url = $url; headers = [pscustomobject]@{ Authorization = $bearer } }
      Apply-Json $path 'mcpServers' $entry
    }
    Trust-CertForNode
    Info "Open a new Claude Code session (type /mcp to check)."
  }

  'codex' {
    $codexHome = if ($env:CODEX_HOME) { $env:CODEX_HOME } else { Join-Path $home_ '.codex' }
    $path = if ($ConfigPath) { $ConfigPath } else { Join-Path $codexHome 'config.toml' }
    Apply-Codex $path
    Show-CertHint
    Info "Restart Codex (type /mcp in Codex to check)."
  }

  'cursor' {
    $path = if ($ConfigPath) { $ConfigPath } else { Join-Path $home_ '.cursor\mcp.json' }
    $entry = [pscustomobject]@{ url = $url; headers = [pscustomobject]@{ Authorization = $bearer } }
    Apply-Json $path 'mcpServers' $entry
    Trust-CertForNode
    Info "Restart Cursor, then Settings > MCP: 'minecraft' should have a green dot."
  }

  'vscode' {
    if ($ConfigPath) { $paths = @($ConfigPath) } else {
      $paths = @()
      foreach ($d in @('Code', 'Code - Insiders', 'VSCodium')) {
        if (Test-Path (Join-Path $env:APPDATA $d)) { $paths += (Join-Path $env:APPDATA "$d\User\mcp.json") }
      }
      if ($paths.Count -eq 0) { $paths = @((Join-Path $env:APPDATA 'Code\User\mcp.json')) }
    }
    $entry = [pscustomobject]@{ type = 'http'; url = $url; headers = [pscustomobject]@{ Authorization = $bearer } }
    foreach ($p in $paths) { Apply-Json $p 'servers' $entry }
    Trust-CertForNode
    Info "In VS Code: Chat > Agent mode > tools icon: 'minecraft' should appear (accept trusting the server)."
  }

  'windsurf' {
    $path = if ($ConfigPath) { $ConfigPath } else { Join-Path $home_ '.codeium\windsurf\mcp_config.json' }
    $entry = [pscustomobject]@{ serverUrl = $url; headers = [pscustomobject]@{ Authorization = $bearer } }
    Apply-Json $path 'mcpServers' $entry
    Trust-CertForNode
    Info "Restart Windsurf."
  }

  'gemini' {
    $path = if ($ConfigPath) { $ConfigPath } else { Join-Path $home_ '.gemini\settings.json' }
    $entry = [pscustomobject]@{ httpUrl = $url; headers = [pscustomobject]@{ Authorization = $bearer } }
    Apply-Json $path 'mcpServers' $entry
    Trust-CertForNode
    Info "Restart Gemini CLI (type /mcp to check)."
  }

  'other' {
    Write-Host ""
    Write-Host "  Address (MCP, HTTP) : $url"
    Write-Host "  Header              : Authorization: $bearer"
    Write-Host "  (or add ?token=... to the address if your AI does not support headers)"
    if ($https) { Write-Host "  Certificate         : $certFile (self-signed, your AI must trust it)" }
    Write-Host ""
    $allow = if ($https) { '' } else { ' --allow-http' }
    Write-Host "  If your AI only speaks 'stdio': npx -y mcp-remote $url$allow --header `"Authorization:Bearer <token>`""
    exit 0
  }
}

if ($script:okCount -eq 0 -and $script:koCount -gt 0) { Fail "No file could be changed (see the messages above)." }

# ---------- 7. Test ----------
if (-not $Remove) {
  Write-Host ""
  try {
    if ($https) {
      # trust exactly the mod's certificate for this one request, nothing else
      [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
      $thumb = (New-Object System.Security.Cryptography.X509Certificates.X509Certificate2($certFile)).GetCertHashString()
      [Net.ServicePointManager]::ServerCertificateValidationCallback = { param($s, $c, $ch, $e) $c.GetCertHashString() -eq $thumb }.GetNewClosure()
    }
    $null = Invoke-RestMethod -Uri $url -Method Post -Headers @{ Authorization = $bearer } -ContentType 'application/json' `
      -Body '{"jsonrpc":"2.0","id":1,"method":"ping"}' -TimeoutSec 3
    Ok "Minecraft responds: the mod is reachable."
  } catch {
    Info "Minecraft did not answer ($($_.Exception.Message))."
    Info "If the game is not running that's fine: the connection happens automatically the next time it runs."
  } finally {
    [Net.ServicePointManager]::ServerCertificateValidationCallback = $null
  }
  Write-Host ""
  Info "Done. Nothing else to do: start Minecraft, then your AI, and ask it e.g. 'Give me the status of the Minecraft server'."
  Info "To disconnect: run the same command again with -Remove"
} else {
  Ok "Connection removed."
}
