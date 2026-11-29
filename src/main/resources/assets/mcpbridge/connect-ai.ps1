<#
.SYNOPSIS
  Connecte Minecraft MCP Bridge a ton IA (a faire UNE SEULE FOIS).

.DESCRIPTION
  Ajoute (ou retire) une seule entree nommee "minecraft" dans la configuration de l'IA choisie.
  - Rien d'autre n'est modifie, et une sauvegarde (.mcpbridge.bak) est creee avant la premiere modification.
  - Apres ca, la connexion est automatique a chaque lancement du jeu.
  - Il faut avoir lance Minecraft (avec le mod) au moins une fois, pour que le token existe.
  - Les fichiers de config sont retrouves automatiquement, meme si leurs dossiers portent des noms inhabituels
    (installation Microsoft Store, dossier de donnees renomme, etc.).

.PARAMETER Ai
  claude-desktop | claude-code | codex | cursor | vscode | windsurf | gemini | other
  (sans ce parametre, un menu s'affiche)

.PARAMETER GameDir
  Dossier de Minecraft (defaut : %APPDATA%\.minecraft). A changer avec Prism, CurseForge, etc.

.PARAMETER ConfigPath
  (Optionnel) Chemin exact du fichier de config de l'IA, pour passer outre la detection automatique.

.PARAMETER Remove
  Retire la connexion de l'IA choisie.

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
function Warn($m) { Write-Host "ATTENTION  $m" -ForegroundColor Yellow }
function Fail($m) { Write-Host "ERREUR  $m" -ForegroundColor Red; exit 1 }

# ---------- 1. Lire la config du mod ----------
$cfgFile = Join-Path $GameDir 'config\mcpbridge.json'
if (-not (Test-Path $cfgFile)) {
  Fail "Config du mod introuvable : $cfgFile`n    -> Lance Minecraft une fois avec le mod installe, puis relance cette commande.`n    -> Si ton Minecraft est ailleurs (Prism, CurseForge...), ajoute : -GameDir `"C:\chemin\vers\dossier\minecraft`""
}
try { $cfg = Get-Content $cfgFile -Raw | ConvertFrom-Json } catch { Fail "mcpbridge.json illisible : $($_.Exception.Message)" }
$token = [string]$cfg.token
$port  = if ($cfg.port) { [int]$cfg.port } else { 25876 }
$bind  = if ($cfg.bind -and $cfg.bind -ne '0.0.0.0') { [string]$cfg.bind } else { '127.0.0.1' }
if ($token.Length -lt 16) { Fail "Token invalide dans $cfgFile (relance Minecraft pour en generer un)." }
$url = "http://${bind}:${port}/mcp"
$bearer = "Bearer $token"
$home_ = $env:USERPROFILE

# ---------- 2. Ecriture JSON sure (leve une exception si le fichier est invalide : on n'y touche pas) ----------
function Set-JsonEntry([string]$path, [string]$rootKey, $entry) {
  $dir = Split-Path $path -Parent
  if (-not (Test-Path $dir)) { New-Item -ItemType Directory -Force $dir | Out-Null }
  $obj = $null
  if (Test-Path $path) {
    $raw = Get-Content $path -Raw
    if ($raw -and $raw.Trim().Length -gt 0) {
      try { $obj = $raw | ConvertFrom-Json } catch { throw "ce n'est pas un JSON valide, je n'y touche pas ($($_.Exception.Message))" }
    }
    $bak = "$path.mcpbridge.bak"
    if (-not (Test-Path $bak)) { Copy-Item $path $bak; Info "Sauvegarde : $bak" }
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
  try { Set-JsonEntry $path $rootKey $entry; Ok "Fichier mis a jour : $path"; $script:okCount++ }
  catch { Warn "Echec sur $path : $($_.Exception.Message)"; $script:koCount++ }
}

# ---------- 3. Ecriture TOML (Codex) : uniquement le bloc [mcp_servers.minecraft] ----------
function Apply-Codex([string]$path) {
  try {
    $dir = Split-Path $path -Parent
    if (-not (Test-Path $dir)) { New-Item -ItemType Directory -Force $dir | Out-Null }
    $lines = @()
    if (Test-Path $path) {
      $lines = @(Get-Content $path)
      $bak = "$path.mcpbridge.bak"
      if (-not (Test-Path $bak)) { Copy-Item $path $bak; Info "Sauvegarde : $bak" }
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
    Ok "Fichier mis a jour : $path"; $script:okCount++
  } catch { Warn "Echec sur $path : $($_.Exception.Message)"; $script:koCount++ }
}

# ---------- 4. Recherche de fichiers par NOM (rapide, bornee, sans dependre des noms de dossiers) ----------
# Parcours en largeur avec garde-fous : profondeur max, temps max, dossiers de cache ignores.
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
        # mode rapide : sous le 1er niveau, on ne descend que dans les dossiers dont le nom evoque Claude/Anthropic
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

  # a) emplacements habituels
  $all.Add((Join-Path $env:APPDATA "Claude\$name"))
  # b) version Microsoft Store / MSIX : on demande a Windows le nom exact du paquet
  try {
    foreach ($pk in (Get-AppxPackage -Name '*Claude*' -ErrorAction Stop)) {
      $all.Add((Join-Path $env:LOCALAPPDATA "Packages\$($pk.PackageFamilyName)\LocalCache\Roaming\Claude\$name"))
      $all.Add((Join-Path $env:LOCALAPPDATA "Packages\$($pk.PackageFamilyName)\LocalCache\Local\Claude\$name"))
    }
  } catch { }
  # c) recherche rapide par nom de fichier (dossiers evoquant Claude/Anthropic)
  foreach ($f in (Find-ConfigFiles $name @($env:LOCALAPPDATA, $env:APPDATA) 7 5 $true)) { $all.Add($f) }

  $res = @(); $seen = @{}
  foreach ($p in $all) {
    if ((Test-Path $p) -and -not $seen.ContainsKey($p.ToLower()) -and ($p -notmatch '\.(bak|old|tmp)$')) { $seen[$p.ToLower()] = $true; $res += $p }
  }
  # d) rien trouve ? recherche large (tous les dossiers, plus lente)
  if ($res.Count -eq 0) {
    Info "Recherche approfondie du fichier de config de Claude Desktop (quelques secondes)..."
    foreach ($f in (Find-ConfigFiles $name @($env:LOCALAPPDATA, $env:APPDATA, $env:USERPROFILE) 6 15 $false)) {
      if (-not $seen.ContainsKey($f.ToLower()) -and ($f -notmatch '\.(bak|old|tmp)$')) { $seen[$f.ToLower()] = $true; $res += $f }
    }
  }
  # le plus recemment utilise d'abord (c'est le fichier "vivant")
  return @($res | Sort-Object { (Get-Item $_).LastWriteTime } -Descending)
}

function Get-ClaudeDesktopProcess {
  Get-Process -Name 'claude' -ErrorAction SilentlyContinue |
    Where-Object { $_.Path -and ($_.Path -match 'WindowsApps\\.*Claude|AnthropicClaude|\\Programs\\Claude\\') } |
    Select-Object -First 1
}

# ---------- 5. Les IA supportees ----------
$targets = [ordered]@{
  'claude-desktop' = 'Claude Desktop (application Windows, y compris version Microsoft Store)'
  'claude-code'    = 'Claude Code (terminal)'
  'codex'          = 'OpenAI Codex (CLI / extension)'
  'cursor'         = 'Cursor'
  'vscode'         = 'VS Code (GitHub Copilot / agent)'
  'windsurf'       = 'Windsurf'
  'gemini'         = 'Gemini CLI'
  'other'          = 'Autre IA : affiche juste l''adresse et le token'
}

if (-not $Ai) {
  Write-Host ""
  Info "Quelle IA veux-tu connecter ?"
  $keys = @($targets.Keys)
  for ($i = 0; $i -lt $keys.Count; $i++) { Write-Host ("  {0}) {1}" -f ($i + 1), $targets[$keys[$i]]) }
  $n = Read-Host "Numero"
  if ($n -notmatch '^\d+$' -or [int]$n -lt 1 -or [int]$n -gt $keys.Count) { Fail "Choix invalide." }
  $Ai = $keys[[int]$n - 1]
}
$Ai = $Ai.ToLower()
if (-not $targets.Contains($Ai)) { Fail "IA inconnue : '$Ai'. Choix possibles : $($targets.Keys -join ', ')" }

Write-Host ""
$verb = if ($Remove) { "Retrait de" } else { "Connexion de" }
Info "$verb $($targets[$Ai]) ..."

switch ($Ai) {

  'claude-desktop' {
    if (-not $Remove) {
      if (-not (Get-Command npx -ErrorAction SilentlyContinue)) {
        Warn "Node.js (npx) est introuvable. Claude Desktop en a besoin pour se connecter a Minecraft."
        Warn "Installe-le (version LTS) : https://nodejs.org puis relance cette commande."
        exit 1
      }
    }
    if (Get-ClaudeDesktopProcess) {
      Warn "Claude Desktop est ouvert. Quitte-le COMPLETEMENT (icone pres de l'horloge > Quitter), sinon il peut effacer le changement."
      [void](Read-Host "Appuie sur Entree quand c'est fait")
    }
    if ($ConfigPath) { $files = @($ConfigPath) } else { $files = @(Get-ClaudeDesktopConfigs) }
    if ($files.Count -eq 0) {
      $files = @((Join-Path $env:APPDATA 'Claude\claude_desktop_config.json'))
      Warn "Aucun fichier de config Claude Desktop trouve : je cree $($files[0])."
      Warn "Si Claude Desktop ne voit pas 'minecraft' : ouvre Claude Desktop > Parametres > Developpeur > Modifier la config, note le chemin du fichier, puis relance avec -ConfigPath `"chemin`"."
    } else {
      Info "Fichier(s) de config Claude Desktop trouve(s) : $($files.Count)"
    }
    $entry = [pscustomobject]@{
      command = 'npx'
      args    = @('-y', 'mcp-remote', $url, '--allow-http', '--header', 'Authorization:${MCP_AUTH}')
      env     = [pscustomobject]@{ MCP_AUTH = $bearer }
    }
    foreach ($f in $files) { Apply-Json $f 'mcpServers' $entry }
    Info "Rouvre Claude Desktop : 'minecraft' apparait dans Parametres > Developpeur (serveur 'running')."
  }

  'claude-code' {
    $cc = Get-Command claude -ErrorAction SilentlyContinue | Where-Object { $_.CommandType -eq 'Application' -or $_.CommandType -eq 'ExternalScript' } | Select-Object -First 1
    if ($cc) {
      & claude mcp remove $Name --scope user 2>$null | Out-Null
      if (-not $Remove) {
        & claude mcp add --transport http --scope user $Name $url --header "Authorization: $bearer" | Out-Null
        if ($LASTEXITCODE -ne 0) { Fail "'claude mcp add' a echoue." }
      }
      Ok "Claude Code configure via sa commande officielle."; $script:okCount++
    } else {
      $path = if ($ConfigPath) { $ConfigPath } else { Join-Path $home_ '.claude.json' }
      if (-not (Test-Path $path)) { Fail "Claude Code n'est pas installe (commande 'claude' et $path introuvables)." }
      $entry = [pscustomobject]@{ type = 'http'; url = $url; headers = [pscustomobject]@{ Authorization = $bearer } }
      Apply-Json $path 'mcpServers' $entry
    }
    Info "Ouvre une nouvelle session Claude Code (tape /mcp pour verifier)."
  }

  'codex' {
    $codexHome = if ($env:CODEX_HOME) { $env:CODEX_HOME } else { Join-Path $home_ '.codex' }
    $path = if ($ConfigPath) { $ConfigPath } else { Join-Path $codexHome 'config.toml' }
    Apply-Codex $path
    Info "Relance Codex (tape /mcp dans Codex pour verifier)."
  }

  'cursor' {
    $path = if ($ConfigPath) { $ConfigPath } else { Join-Path $home_ '.cursor\mcp.json' }
    $entry = [pscustomobject]@{ url = $url; headers = [pscustomobject]@{ Authorization = $bearer } }
    Apply-Json $path 'mcpServers' $entry
    Info "Redemarre Cursor, puis Settings > MCP : 'minecraft' doit avoir un point vert."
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
    Info "Dans VS Code : Chat > mode Agent > icone outils : 'minecraft' doit apparaitre (accepte la confiance du serveur)."
  }

  'windsurf' {
    $path = if ($ConfigPath) { $ConfigPath } else { Join-Path $home_ '.codeium\windsurf\mcp_config.json' }
    $entry = [pscustomobject]@{ serverUrl = $url; headers = [pscustomobject]@{ Authorization = $bearer } }
    Apply-Json $path 'mcpServers' $entry
    Info "Redemarre Windsurf."
  }

  'gemini' {
    $path = if ($ConfigPath) { $ConfigPath } else { Join-Path $home_ '.gemini\settings.json' }
    $entry = [pscustomobject]@{ httpUrl = $url; headers = [pscustomobject]@{ Authorization = $bearer } }
    Apply-Json $path 'mcpServers' $entry
    Info "Relance Gemini CLI (tape /mcp pour verifier)."
  }

  'other' {
    Write-Host ""
    Write-Host "  Adresse (MCP, HTTP) : $url"
    Write-Host "  En-tete             : Authorization: $bearer"
    Write-Host "  (ou ajoute ?token=... a l'adresse si ton IA ne gere pas les en-tetes)"
    Write-Host ""
    Write-Host "  Si ton IA ne parle qu'en 'stdio' : npx -y mcp-remote $url --allow-http --header `"Authorization:Bearer <token>`""
    exit 0
  }
}

if ($script:okCount -eq 0 -and $script:koCount -gt 0) { Fail "Aucun fichier n'a pu etre modifie (voir les messages ci-dessus)." }

# ---------- 6. Test ----------
if (-not $Remove) {
  Write-Host ""
  try {
    $null = Invoke-RestMethod -Uri $url -Method Post -Headers @{ Authorization = $bearer } -ContentType 'application/json' `
      -Body '{"jsonrpc":"2.0","id":1,"method":"ping"}' -TimeoutSec 3
    Ok "Minecraft repond : le mod est bien joignable."
  } catch {
    Info "Minecraft n'est pas lance en ce moment : c'est normal. La connexion se fera toute seule au prochain lancement du jeu."
  }
  Write-Host ""
  Info "Termine. Tu n'as plus rien a refaire : lance Minecraft, puis ton IA, et dis-lui par exemple 'Donne-moi l'etat du serveur Minecraft'."
  Info "Pour deconnecter : relance la meme commande avec -Remove"
} else {
  Ok "Connexion retiree."
}
