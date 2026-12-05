# Checks an environment file BEFORE a deployment: refuses placeholders, weak or reused secrets,
# insecure settings, and a .env file that Git would commit. It never prints a secret value.
#
#   powershell -ExecutionPolicy Bypass -File scripts\preflight.ps1 -EnvFile .env.production
#   powershell -ExecutionPolicy Bypass -File scripts\preflight.ps1 -EnvFile .env -Local     (development rules)
#
# Exit code 0 = no blocking problem, 1 = at least one blocking problem.
param(
    [string]$EnvFile = ".env.production",
    [switch]$Local
)
$ErrorActionPreference = "Stop"
$problems = New-Object System.Collections.Generic.List[string]
$warnings = New-Object System.Collections.Generic.List[string]

if (-not (Test-Path $EnvFile)) {
    Write-Host "FAIL: $EnvFile does not exist. Copy .env.production.example to $EnvFile and fill it in."
    exit 1
}

# --- read KEY=VALUE lines (comments and blank lines ignored)
$vars = @{}
foreach ($line in Get-Content $EnvFile) {
    $t = $line.Trim()
    if ($t -eq "" -or $t.StartsWith("#")) { continue }
    $i = $t.IndexOf("=")
    if ($i -lt 1) { continue }
    $vars[$t.Substring(0, $i).Trim()] = $t.Substring($i + 1).Trim()
}

function Get-Var($name) { if ($vars.ContainsKey($name)) { return $vars[$name] } else { return "" } }

$placeholder = '(?i)(change_?me|replace_?with|example|your[-_ ]?password|^password$|^secret$|^admin$|^test$)'

foreach ($name in @("DB_NAME", "DB_USER", "DB_PASSWORD", "MINIO_IMAGE", "MINIO_ROOT_USER", "MINIO_ROOT_PASSWORD", "JWT_SECRET")) {
    if ((Get-Var $name) -eq "") { $problems.Add("$name is missing or empty") }
}
foreach ($name in @("DB_PASSWORD", "MINIO_ROOT_PASSWORD", "JWT_SECRET", "MINIO_ROOT_USER")) {
    $v = Get-Var $name
    if ($v -ne "" -and $v -match $placeholder) { $problems.Add("$name still contains a placeholder or an obvious example value") }
    if ($v -match '^["'']|["'']$') { $problems.Add("$name is wrapped in quotes; remove them (the quotes would become part of the value)") }
}

if (-not $Local) {
    # Production rules
    foreach ($name in @("DB_PASSWORD", "MINIO_ROOT_PASSWORD")) {
        if ((Get-Var $name).Length -lt 20) { $problems.Add("$name must be at least 20 characters in production") }
    }
    if ((Get-Var "COOKIE_SECURE") -ne "true") { $problems.Add("COOKIE_SECURE must be true in production (HTTPS only cookies)") }
    if ((Get-Var "SWAGGER_ENABLED") -eq "true") { $warnings.Add("SWAGGER_ENABLED=true exposes the API documentation; recommended false in production") }
    if ((Get-Var "MINIO_IMAGE") -match ':latest$') { $warnings.Add("MINIO_IMAGE uses the ':latest' tag; pin a version or digest when your registry allows it") }
    if ((Get-Var "CORS_ALLOWED_ORIGINS") -match 'localhost|127\.0\.0\.1') { $warnings.Add("CORS_ALLOWED_ORIGINS still lists localhost") }
    if ((Get-Var "DB_PASSWORD") -eq "change_me_please" -or (Get-Var "MINIO_ROOT_PASSWORD") -eq "change_me_please_too") {
        $problems.Add("a value from .env.example (the development file) is being used in production")
    }
}

# --- the JWT secret must be Base64 of at least 32 bytes
$jwt = Get-Var "JWT_SECRET"
if ($jwt -ne "") {
    try {
        $bytes = [Convert]::FromBase64String($jwt)
        if ($bytes.Length -lt 32) { $problems.Add("JWT_SECRET decodes to $($bytes.Length) bytes; at least 32 are required") }
    } catch {
        $problems.Add("JWT_SECRET is not valid Base64")
    }
}

# --- the three secrets must differ from each other (compared without printing them)
$secrets = @{ DB_PASSWORD = (Get-Var "DB_PASSWORD"); MINIO_ROOT_PASSWORD = (Get-Var "MINIO_ROOT_PASSWORD"); JWT_SECRET = $jwt }
$names = @($secrets.Keys)
for ($a = 0; $a -lt $names.Count; $a++) {
    for ($b = $a + 1; $b -lt $names.Count; $b++) {
        if ($secrets[$names[$a]] -ne "" -and $secrets[$names[$a]] -eq $secrets[$names[$b]]) {
            $problems.Add("$($names[$a]) and $($names[$b]) are identical; every secret must be unique")
        }
    }
}

# --- Git must never see this file
$git = Get-Command git -ErrorAction SilentlyContinue
if ($git) {
    $ErrorActionPreference = "Continue"   # git writes to stderr when a file is untracked; that is an answer, not an error
    $inRepo = (& git rev-parse --is-inside-work-tree 2>$null)
    if ($inRepo -eq "true") {
        $tracked = (& git ls-files --error-unmatch -- $EnvFile 2>$null)
        if ($LASTEXITCODE -eq 0 -and $tracked) { $problems.Add("$EnvFile is TRACKED by Git. Run: git rm --cached $EnvFile  (and rotate every secret in it)") }
        & git check-ignore -q -- $EnvFile 2>$null
        if ($LASTEXITCODE -ne 0) { $problems.Add("$EnvFile is not ignored by Git (.gitignore). Add it before you commit anything") }
    }
}

foreach ($w in $warnings) { Write-Host "WARN: $w" }
if ($problems.Count -gt 0) {
    foreach ($p in $problems) { Write-Host "FAIL: $p" }
    Write-Host ""
    Write-Host "Preflight FAILED ($($problems.Count) problem(s)). Nothing was started."
    exit 1
}
Write-Host "Preflight passed for $EnvFile ($(if ($Local) { 'development' } else { 'production' }) rules)."
exit 0
