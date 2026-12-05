# CloudSync - browser session (cookie) smoke test, Phase 6 (PowerShell 5.1 or later)
#
# Runs against a RUNNING application (mvn spring-boot:run) with PostgreSQL and MinIO up.
# Checks the parts of Phase 6 that the browser depends on: static pages are served with security headers,
# login sets an HttpOnly SameSite=Strict cookie, the cookie authenticates API calls, the CSRF header rule
# works, logout clears the cookie, and the old Bearer-token way still works.
# Creates one new user with a random email. Uses curl.exe with a cookie jar, like a browser would.
#
# Usage:   powershell -ExecutionPolicy Bypass -File .\scripts\frontend-smoke-test.ps1

param([string]$BaseUrl = "http://localhost:8080")

$api = "$BaseUrl/api/v1"
$script:failures = 0
$work = Join-Path $env:TEMP ("cloudsync-frontend-" + [guid]::NewGuid().ToString("N"))
New-Item -ItemType Directory -Path $work | Out-Null
$jar = Join-Path $work "cookies.txt"
$csrf = "X-Requested-With: CloudSync"

function Check-True {
    param([string]$Name, [bool]$Condition, [string]$Detail = "")
    if ($Condition) { Write-Host ("PASS  {0}" -f $Name) -ForegroundColor Green }
    else {
        Write-Host ("FAIL  {0}" -f $Name) -ForegroundColor Red
        if ($Detail) { Write-Host ("      {0}" -f $Detail) -ForegroundColor DarkGray }
        $script:failures++
    }
}

# Runs curl.exe. Returns Status, Body, Headers (text of the response headers) and the saved body file.
function Invoke-Curl {
    param([string[]]$CurlArgs, [string]$OutFile = $null)
    $id = [guid]::NewGuid().ToString("N")
    if (-not $OutFile) { $OutFile = Join-Path $work ($id + ".out") }
    $hdr = Join-Path $work ($id + ".hdr")
    $status = & curl.exe -s -o $OutFile -D $hdr -w "%{http_code}" @CurlArgs
    $body = ""
    if ((Test-Path $OutFile) -and ((Get-Item $OutFile).Length -lt 2000000)) { $body = [System.IO.File]::ReadAllText($OutFile) }
    $headers = ""
    if (Test-Path $hdr) { $headers = [System.IO.File]::ReadAllText($hdr) }
    return [pscustomobject]@{ Status = [int]$status; Body = $body; Headers = $headers; File = $OutFile }
}

function Check-Status {
    param([string]$Name, [int]$Expected, $Result)
    Check-True $Name ($Result.Status -eq $Expected) ("expected HTTP $Expected, got $($Result.Status), body: $($Result.Body)")
}

try {
    Write-Host "== static frontend ==" -ForegroundColor Cyan
    foreach ($page in @("login.html", "register.html", "index.html", "files.html", "upload.html", "file.html", "profile.html", "css/app.css", "js/api.js")) {
        $r = Invoke-Curl @("$BaseUrl/$page")
        Check-Status "GET /$page is public" 200 $r
    }
    $r = Invoke-Curl @("$BaseUrl/")
    Check-Status "GET / serves the dashboard page" 200 $r
    $r = Invoke-Curl @("$BaseUrl/login.html")
    Check-True "Content-Security-Policy header present" ($r.Headers -match "(?im)^Content-Security-Policy:.*default-src 'self'") $r.Headers
    Check-True "CSP forbids framing" ($r.Headers -match "frame-ancestors 'none'")
    Check-True "X-Content-Type-Options: nosniff present" ($r.Headers -match "(?im)^X-Content-Type-Options:\s*nosniff")
    $r = Invoke-Curl @("$BaseUrl/some-unknown-page.html")
    Check-Status "unknown paths still answer 401 (no path discovery)" 401 $r
    $r = Invoke-Curl @("$BaseUrl/swagger-ui.html")
    if ($r.Status -eq 404 -or $r.Status -eq 401) {
        Write-Host "INFO  Swagger UI is disabled (SWAGGER_ENABLED=false); skipping the reachability check" -ForegroundColor Yellow
    } else {
        Check-True "Swagger UI still reachable" ($r.Status -eq 200 -or $r.Status -eq 302) "status $($r.Status)"
    }
    $r = Invoke-Curl @("$BaseUrl/swagger-ui/index.html")
    Check-True "Swagger UI is not given the strict CSP (it needs inline scripts)" (-not ($r.Headers -match "(?im)^Content-Security-Policy:"))

    Write-Host "== register and login ==" -ForegroundColor Cyan
    $email = "smoke-frontend-" + [guid]::NewGuid().ToString("N").Substring(0, 12) + "@example.com"
    $password = "correct-horse-battery"
    $reg = @{ name = "Frontend Tester"; email = $email; password = $password } | ConvertTo-Json -Compress
    $regFile = Join-Path $work "reg.json"; [System.IO.File]::WriteAllText($regFile, $reg)
    $r = Invoke-Curl @("-X", "POST", "-H", "Content-Type: application/json", "--data-binary", "@$regFile", "$api/auth/register")
    Check-Status "register" 201 $r
    $loginFile = Join-Path $work "login.json"
    [System.IO.File]::WriteAllText($loginFile, (@{ email = $email; password = $password } | ConvertTo-Json -Compress))
    $login = Invoke-Curl @("-X", "POST", "-H", "Content-Type: application/json", "--data-binary", "@$loginFile", "-c", $jar, "$api/auth/login")
    Check-Status "login" 200 $login
    $bearer = ($login.Body | ConvertFrom-Json).accessToken
    Check-True "login sets the session cookie" ($login.Headers -match "(?im)^Set-Cookie:\s*cloudsync_session=") $login.Headers
    Check-True "cookie is HttpOnly" ($login.Headers -match "(?im)^Set-Cookie:.*HttpOnly")
    Check-True "cookie is SameSite=Strict" ($login.Headers -match "(?im)^Set-Cookie:.*SameSite=Strict")
    Check-True "cookie is limited to /api" ($login.Headers -match "(?im)^Set-Cookie:.*Path=/api")
    Check-True "cookie has a lifetime (Max-Age)" ($login.Headers -match "(?im)^Set-Cookie:.*Max-Age=\d+")
    $badJson = Join-Path $work "bad.json"
    [System.IO.File]::WriteAllText($badJson, (@{ email = $email; password = "wrong-password-xx" } | ConvertTo-Json -Compress))
    $r = Invoke-Curl @("-X", "POST", "-H", "Content-Type: application/json", "--data-binary", "@$badJson", "$api/auth/login")
    Check-Status "wrong password gives 401" 401 $r
    Check-True "a failed login sets no cookie" (-not ($r.Headers -match "(?im)^Set-Cookie:"))

    Write-Host "== cookie authentication ==" -ForegroundColor Cyan
    $r = Invoke-Curl @("-b", $jar, "$api/auth/me")
    Check-Status "GET /auth/me with only the cookie" 200 $r
    Check-True "it is the right user" ((($r.Body | ConvertFrom-Json).email) -eq $email)
    $r = Invoke-Curl @("$api/auth/me")
    Check-Status "GET /auth/me without cookie or token" 401 $r
    $r = Invoke-Curl @("-b", "cloudsync_session=not-a-real-token", "$api/auth/me")
    Check-Status "a forged cookie is rejected" 401 $r

    $text = Join-Path $work "notes.txt"
    [System.IO.File]::WriteAllText($text, "hello from the frontend smoke test " + [guid]::NewGuid())
    $expectedHash = (Get-FileHash -Algorithm SHA256 -Path $text).Hash.ToLower()

    Write-Host "== CSRF header rule ==" -ForegroundColor Cyan
    $r = Invoke-Curl @("-b", $jar, "-F", "file=@$text", "$api/files")
    Check-Status "upload with cookie but WITHOUT the header is refused" 403 $r
    Check-True "error code is CSRF_REJECTED" ($r.Body -match "CSRF_REJECTED") $r.Body
    $r = Invoke-Curl @("-b", $jar, "-H", $csrf, "-F", "file=@$text", "$api/files")
    Check-Status "upload with cookie and header" 201 $r
    $file = $r.Body | ConvertFrom-Json
    Check-True "hash is correct" ($file.sha256 -eq $expectedHash)

    $r = Invoke-Curl @("-b", $jar, "$api/files")
    Check-Status "list with the cookie" 200 $r
    Check-True "the file is listed" ((($r.Body | ConvertFrom-Json).content | Where-Object { $_.id -eq $file.id }) -ne $null)
    $dl = Join-Path $work "downloaded.txt"
    $r = Invoke-Curl -CurlArgs @("-b", $jar, "$api/files/$($file.id)/download") -OutFile $dl
    Check-Status "download is a plain GET with the cookie (a normal link works)" 200 $r
    Check-True "downloaded bytes match" ((Get-FileHash -Algorithm SHA256 -Path $dl).Hash.ToLower() -eq $expectedHash)
    Check-True "download is an attachment" ($r.Headers -match "(?im)^Content-Disposition:\s*attachment")

    $r = Invoke-Curl @("-b", $jar, "-X", "DELETE", "$api/files/$($file.id)")
    Check-Status "delete with cookie but WITHOUT the header is refused" 403 $r
    $r = Invoke-Curl @("-b", $jar, "-H", "Authorization: Bearer $bearer", "-X", "DELETE", "$api/files/$($file.id)")
    Check-Status "delete with a Bearer token needs no CSRF header" 204 $r

    Write-Host "== cross-origin requests ==" -ForegroundColor Cyan
    $r = Invoke-Curl @("-X", "OPTIONS", "-H", "Origin: http://evil.example", "-H", "Access-Control-Request-Method: POST",
        "-H", "Access-Control-Request-Headers: x-requested-with", "$api/files")
    Check-True "a foreign site cannot get permission to send the X-Requested-With header" `
        (-not ($r.Headers -match "(?im)^Access-Control-Allow-Origin:") -and -not ($r.Headers -match "(?im)^Access-Control-Allow-Headers:.*x-requested-with")) $r.Headers
    Check-True "credentials are not allowed cross-origin" (-not ($r.Headers -match "(?im)^Access-Control-Allow-Credentials:\s*true"))

    Write-Host "== logout ==" -ForegroundColor Cyan
    $r = Invoke-Curl @("-b", $jar, "-c", $jar, "-X", "POST", "$api/auth/logout")
    Check-Status "logout with cookie but without the header is refused" 403 $r
    $r = Invoke-Curl @("-b", $jar, "-c", $jar, "-H", $csrf, "-X", "POST", "$api/auth/logout")
    Check-Status "logout" 204 $r
    Check-True "logout expires the cookie" ($r.Headers -match "(?im)^Set-Cookie:\s*cloudsync_session=;.*Max-Age=0") $r.Headers
    $r = Invoke-Curl @("-b", $jar, "$api/auth/me")
    Check-Status "after logout the browser is signed out" 401 $r
    $r = Invoke-Curl @("-H", $csrf, "-X", "POST", "$api/auth/logout")
    Check-Status "logout without any cookie is harmless" 204 $r
    $r = Invoke-Curl @("-H", $csrf, "-b", "cloudsync_session=expired-garbage", "-X", "POST", "$api/auth/logout")
    Check-Status "logout with an expired cookie still works" 204 $r
    $r = Invoke-Curl @("-H", "Authorization: Bearer $bearer", "$api/auth/me")
    Write-Host ("INFO  the old Bearer token still answers {0} until it expires: tokens are stateless, logout only clears the cookie (documented limitation)" -f $r.Status) -ForegroundColor Yellow
}
finally {
    Remove-Item -Recurse -Force $work -ErrorAction SilentlyContinue
}

Write-Host ""
if ($script:failures -eq 0) { Write-Host "ALL CHECKS PASSED" -ForegroundColor Green; exit 0 }
else { Write-Host ("{0} CHECK(S) FAILED" -f $script:failures) -ForegroundColor Red; exit 1 }

