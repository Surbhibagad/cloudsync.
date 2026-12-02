# CloudSync - authentication smoke test (PowerShell 5.1 or later)
#
# Runs against a RUNNING application (mvn spring-boot:run) and prints PASS or FAIL for each check.
# It creates a new user with a random email on every run, so it can be run repeatedly.
#
# Usage:   .\scripts\auth-smoke-test.ps1
#          .\scripts\auth-smoke-test.ps1 -BaseUrl http://localhost:8080

param(
    [string]$BaseUrl = "http://localhost:8080"
)

$api = "$BaseUrl/api/v1"
$script:failures = 0

function Invoke-Api {
    param(
        [string]$Method,
        [string]$Path,
        $Body = $null,
        [string]$Token = $null,
        [hashtable]$ExtraHeaders = @{}
    )
    $headers = @{}
    foreach ($key in $ExtraHeaders.Keys) { $headers[$key] = $ExtraHeaders[$key] }
    if ($Token) { $headers["Authorization"] = "Bearer $Token" }

    $params = @{ Method = $Method; Uri = "$api$Path"; UseBasicParsing = $true; Headers = $headers }
    if ($null -ne $Body) {
        $params.ContentType = "application/json"
        if ($Body -is [string]) { $params.Body = $Body } else { $params.Body = ($Body | ConvertTo-Json) }
    }

    try {
        $r = Invoke-WebRequest @params
        return [pscustomobject]@{ Status = [int]$r.StatusCode; Body = $r.Content; Headers = $r.Headers }
    }
    catch {
        $response = $_.Exception.Response
        if ($null -eq $response) { throw }
        $reader = New-Object System.IO.StreamReader($response.GetResponseStream())
        $text = $reader.ReadToEnd()
        $reader.Close()
        return [pscustomobject]@{ Status = [int]$response.StatusCode; Body = $text; Headers = $response.Headers }
    }
}

function Check-Status {
    param([string]$Name, [int]$Expected, $Result)
    if ($Result.Status -eq $Expected) {
        Write-Host ("PASS  {0} (HTTP {1})" -f $Name, $Result.Status) -ForegroundColor Green
    }
    else {
        Write-Host ("FAIL  {0}: expected HTTP {1}, got {2}" -f $Name, $Expected, $Result.Status) -ForegroundColor Red
        Write-Host ("      body: {0}" -f $Result.Body) -ForegroundColor DarkGray
        $script:failures++
    }
}

function Check-True {
    param([string]$Name, [bool]$Condition)
    if ($Condition) {
        Write-Host ("PASS  {0}" -f $Name) -ForegroundColor Green
    }
    else {
        Write-Host ("FAIL  {0}" -f $Name) -ForegroundColor Red
        $script:failures++
    }
}

$email = "smoke-" + ([guid]::NewGuid().ToString("N").Substring(0, 12)) + "@example.com"
$password = "Correct-Horse-Battery-9"

Write-Host ""
Write-Host "== Registration ==" -ForegroundColor Cyan
$r = Invoke-Api POST "/auth/register" @{ name = "Smoke Test"; email = $email; password = $password }
Check-Status "register a new user" 201 $r
Check-True "register response contains no password or hash" (($r.Body -notmatch "password") -and ($r.Body -notmatch '\$2'))

$r = Invoke-Api POST "/auth/register" @{ name = "Smoke Test"; email = $email.ToUpper(); password = $password }
Check-Status "duplicate email (different letter case) is rejected" 409 $r

$r = Invoke-Api POST "/auth/register" @{ name = ""; email = "not-an-email"; password = "short" }
Check-Status "invalid input is rejected" 400 $r
Check-True "validation error does not echo the password" ($r.Body -notmatch "short")

$r = Invoke-Api POST "/auth/register" "{not json"
Check-Status "malformed JSON is rejected" 400 $r

Write-Host ""
Write-Host "== Login ==" -ForegroundColor Cyan
$r = Invoke-Api POST "/auth/login" @{ email = $email; password = $password }
Check-Status "login with the correct password" 200 $r
$token = $null
if ($r.Status -eq 200) { $token = ($r.Body | ConvertFrom-Json).accessToken }
Check-True "login returned an access token" (-not [string]::IsNullOrEmpty($token))

$r = Invoke-Api POST "/auth/login" @{ email = $email; password = "Wrong-Password-123" }
Check-Status "login with a wrong password" 401 $r
$wrongPasswordBody = $r.Body -replace '"timestamp":"[^"]*"', ''

$r = Invoke-Api POST "/auth/login" @{ email = "nobody-" + [guid]::NewGuid().ToString("N") + "@example.com"; password = $password }
Check-Status "login with an unknown email" 401 $r
$unknownEmailBody = $r.Body -replace '"timestamp":"[^"]*"', ''
Check-True "unknown email and wrong password give the identical error" ($wrongPasswordBody -eq $unknownEmailBody)

$r = Invoke-Api POST "/auth/login" @{ email = $email; password = $password } -Token "an.old.expired-token"
Check-Status "login works even if a stale token header is sent" 200 $r

Write-Host ""
Write-Host "== Protected endpoint ==" -ForegroundColor Cyan
$r = Invoke-Api GET "/auth/me"
Check-Status "no token" 401 $r
Check-True "401 sends the WWW-Authenticate header" ($r.Headers["WWW-Authenticate"] -eq "Bearer")

$r = Invoke-Api GET "/auth/me" -Token $token
Check-Status "valid token" 200 $r
if ($r.Status -eq 200) {
    $me = $r.Body | ConvertFrom-Json
    Check-True "me returns the logged-in user's email" ($me.email -eq $email.ToLower())
    Check-True "me contains no password data" (($r.Body -notmatch "password") -and ($r.Body -notmatch '\$2'))
    $myId = $me.id

    $r2 = Invoke-Api GET "/auth/me?userId=00000000-0000-0000-0000-000000000001" -Token $token -ExtraHeaders @{ "X-User-Id" = "00000000-0000-0000-0000-000000000001" }
    Check-True "a user id supplied by the client is ignored" (($r2.Status -eq 200) -and ((($r2.Body | ConvertFrom-Json).id) -eq $myId))
}

Write-Host ""
Write-Host "== Invalid tokens ==" -ForegroundColor Cyan
if ($token) {
    $parts = $token.Split(".")
    $firstChar = if ($parts[2][0] -eq "A") { "B" } else { "A" }
    $tampered = $parts[0] + "." + $parts[1] + "." + $firstChar + $parts[2].Substring(1)
    $r = Invoke-Api GET "/auth/me" -Token $tampered
    Check-Status "tampered signature" 401 $r
}
$r = Invoke-Api GET "/auth/me" -Token "this-is-not-a-jwt"
Check-Status "garbage token" 401 $r
$r = Invoke-Api GET "/files"
Check-Status "unknown URL without token does not reveal that it is missing" 401 $r

Write-Host ""
Write-Host "== Authorization ==" -ForegroundColor Cyan
$r = Invoke-Api GET "/admin/anything" -Token $token
Check-Status "normal user on an admin URL" 403 $r

Write-Host ""
Write-Host "== CORS ==" -ForegroundColor Cyan
$r = Invoke-Api OPTIONS "/auth/login" -ExtraHeaders @{ "Origin" = "http://localhost:5500"; "Access-Control-Request-Method" = "POST" }
Check-Status "preflight from the allowed origin" 200 $r
Check-True "allowed origin is echoed back" ($r.Headers["Access-Control-Allow-Origin"] -eq "http://localhost:5500")
$r = Invoke-Api OPTIONS "/auth/login" -ExtraHeaders @{ "Origin" = "http://evil.example"; "Access-Control-Request-Method" = "POST" }
Check-Status "preflight from another origin" 403 $r

Write-Host ""
if ($script:failures -eq 0) {
    Write-Host "All checks passed." -ForegroundColor Green
}
else {
    Write-Host ("{0} check(s) FAILED." -f $script:failures) -ForegroundColor Red
}
Write-Host "Test user created: $email"
