# CloudSync - file management smoke test (PowerShell 5.1 or later)
#
# Runs against a RUNNING application (mvn spring-boot:run) with PostgreSQL and MinIO up.
# Creates two new users with random emails on every run. Prints PASS or FAIL for each check.
# Uses curl.exe (included with Windows 10/11) because it handles multipart uploads reliably.
#
# Usage:   .\scripts\files-smoke-test.ps1
#          .\scripts\files-smoke-test.ps1 -SkipLargeTest      (skips the 101 MB upload)

param(
    [string]$BaseUrl = "http://localhost:8080",
    [switch]$SkipLargeTest
)

$api = "$BaseUrl/api/v1"
$script:failures = 0
$work = Join-Path $env:TEMP ("cloudsync-smoke-" + [guid]::NewGuid().ToString("N"))
New-Item -ItemType Directory -Path $work | Out-Null

function Check-True {
    param([string]$Name, [bool]$Condition, [string]$Detail = "")
    if ($Condition) { Write-Host ("PASS  {0}" -f $Name) -ForegroundColor Green }
    else {
        Write-Host ("FAIL  {0}" -f $Name) -ForegroundColor Red
        if ($Detail) { Write-Host ("      {0}" -f $Detail) -ForegroundColor DarkGray }
        $script:failures++
    }
}

# Runs curl.exe and returns Status, Body (text) and the saved output file.
function Invoke-Curl {
    param([string[]]$CurlArgs, [string]$OutFile = $null)
    if (-not $OutFile) { $OutFile = Join-Path $work ([guid]::NewGuid().ToString("N") + ".out") }
    $status = & curl.exe -s -o $OutFile -w "%{http_code}" @CurlArgs
    $body = ""
    if (Test-Path $OutFile) { $body = [System.IO.File]::ReadAllText($OutFile) }
    return [pscustomobject]@{ Status = [int]$status; Body = $body; File = $OutFile }
}

function Check-Status {
    param([string]$Name, [int]$Expected, $Result)
    Check-True $Name ($Result.Status -eq $Expected) ("expected HTTP $Expected, got $($Result.Status), body: $($Result.Body)")
}

function Json($result) { return ($result.Body | ConvertFrom-Json) }

function New-User {
    $email = "smoke-files-" + [guid]::NewGuid().ToString("N").Substring(0, 12) + "@example.com"
    $password = "correct-horse-battery"
    $reg = @{ name = "Smoke Tester"; email = $email; password = $password } | ConvertTo-Json
    Invoke-RestMethod -Method Post -Uri "$api/auth/register" -ContentType "application/json" -Body $reg | Out-Null
    $login = @{ email = $email; password = $password } | ConvertTo-Json
    $token = (Invoke-RestMethod -Method Post -Uri "$api/auth/login" -ContentType "application/json" -Body $login).accessToken
    return $token
}

function Write-Bytes([string]$path, [byte[]]$bytes) { [System.IO.File]::WriteAllBytes($path, $bytes) }

try {
    Write-Host "== setup: two users ==" -ForegroundColor Cyan
    $alice = New-User
    $bob = New-User
    $authA = "Authorization: Bearer $alice"
    $authB = "Authorization: Bearer $bob"

    # ---------- test files
    $textBytes = [System.Text.Encoding]::UTF8.GetBytes("hello cloudsync " + [guid]::NewGuid())
    $textPath = Join-Path $work "notes.txt"
    Write-Bytes $textPath $textBytes
    $expectedHash = (Get-FileHash -Algorithm SHA256 -Path $textPath).Hash.ToLower()

    $pngBytes = [byte[]](0x89,0x50,0x4E,0x47,0x0D,0x0A,0x1A,0x0A,0,0,0,0)
    $pngPath = Join-Path $work "picture.png"
    Write-Bytes $pngPath $pngBytes

    Write-Host "== upload ==" -ForegroundColor Cyan
    $r = Invoke-Curl @("-H", $authA, "-F", "file=@$textPath", "$api/files")
    Check-Status "upload text file" 201 $r
    $file = Json $r
    Check-True "response has id" ($file.id -match "^[0-9a-f-]{36}$")
    Check-True "stored name is notes.txt" ($file.originalFilename -eq "notes.txt")
    Check-True "content type decided by server" ($file.contentType -eq "text/plain")
    Check-True "size matches" ($file.sizeBytes -eq $textBytes.Length)
    Check-True "SHA-256 matches local hash" ($file.sha256 -eq $expectedHash) "server=$($file.sha256) local=$expectedHash"
    Check-True "object key not exposed" ($r.Body -notmatch "objectKey")

    $r = Invoke-Curl @("-H", $authA, "-F", "file=@$pngPath", "$api/files")
    Check-Status "upload png" 201 $r
    $png = Json $r

    Write-Host "== validation ==" -ForegroundColor Cyan
    $exePath = Join-Path $work "tool.exe"; Write-Bytes $exePath ([byte[]](0x4D,0x5A,1,2,3))
    Check-Status "reject .exe (415)" 415 (Invoke-Curl @("-H", $authA, "-F", "file=@$exePath", "$api/files"))

    $fakePng = Join-Path $work "fake.png"; Write-Bytes $fakePng $textBytes
    Check-Status "reject text renamed to .png (415)" 415 (Invoke-Curl @("-H", $authA, "-F", "file=@$fakePng", "$api/files"))

    $emptyPath = Join-Path $work "empty.txt"; Write-Bytes $emptyPath ([byte[]]@())
    Check-Status "reject empty file (400)" 400 (Invoke-Curl @("-H", $authA, "-F", "file=@$emptyPath", "$api/files"))

    Check-Status "reject request without file part (400)" 400 (Invoke-Curl @("-H", $authA, "-F", "other=hello", "$api/files"))

    $r = Invoke-Curl @("-H", $authA, "-F", "file=@$textPath;filename=../../etc/evil.txt", "$api/files")
    Check-Status "path traversal name accepted but cleaned" 201 $r
    Check-True "traversal name reduced to evil.txt" ((Json $r).originalFilename -eq "evil.txt") $r.Body

    if (-not $SkipLargeTest) {
        $bigPath = Join-Path $work "big.txt"
        $fs = [System.IO.File]::Create($bigPath)
        $chunk = New-Object byte[] (1MB); for ($i = 0; $i -lt $chunk.Length; $i++) { $chunk[$i] = 97 }
        for ($i = 0; $i -lt 101; $i++) { $fs.Write($chunk, 0, $chunk.Length) }
        $fs.Close()
        $r = Invoke-Curl @("-H", $authA, "-F", "file=@$bigPath", "$api/files")
        Check-True "reject 101 MB file (413, or connection closed)" (($r.Status -eq 413) -or ($r.Status -eq 0)) "got $($r.Status)"
        Remove-Item $bigPath -Force
    }

    Write-Host "== metadata and download ==" -ForegroundColor Cyan
    $r = Invoke-Curl @("-H", $authA, "$api/files/$($file.id)")
    Check-Status "get metadata" 200 $r

    $dl = Join-Path $work "downloaded.txt"
    $r = Invoke-Curl @("-H", $authA, "-D", (Join-Path $work "headers.txt"), "$api/files/$($file.id)/download") -OutFile $dl
    Check-Status "download" 200 $r
    $downloadedHash = (Get-FileHash -Algorithm SHA256 -Path $dl).Hash.ToLower()
    Check-True "downloaded bytes identical to uploaded" ($downloadedHash -eq $expectedHash)
    $headers = Get-Content (Join-Path $work "headers.txt") -Raw
    Check-True "download is an attachment" ($headers -match "(?i)content-disposition:\s*attachment")
    Check-True "nosniff header present" ($headers -match "(?i)x-content-type-options:\s*nosniff")

    Write-Host "== list, search, filter, paging, sorting ==" -ForegroundColor Cyan
    $r = Invoke-Curl @("-H", $authA, "$api/files")
    Check-Status "list" 200 $r
    Check-True "list has 3 files" ((Json $r).totalElements -eq 3) $r.Body

    $r = Invoke-Curl @("-H", $authA, "$api/files?q=NOTES")
    Check-True "search is case-insensitive" ((Json $r).totalElements -eq 1) $r.Body

    $r = Invoke-Curl @("-H", $authA, "$api/files?q=%25")
    Check-True "percent sign searched literally (no match)" ((Json $r).totalElements -eq 0) $r.Body

    $r = Invoke-Curl @("-H", $authA, "$api/files?contentType=image/*")
    Check-True "filter image/* finds only the png" (((Json $r).totalElements -eq 1) -and ((Json $r).content[0].id -eq $png.id)) $r.Body

    $r = Invoke-Curl @("-H", $authA, "$api/files?minSize=100")
    Check-True "filter minSize=100 finds nothing" ((Json $r).totalElements -eq 0) $r.Body

    $r = Invoke-Curl @("-H", $authA, "$api/files?size=2&page=0&sort=originalFilename,asc")
    $page = Json $r
    Check-True "paging: 2 per page, 3 total, 2 pages" (($page.content.Count -eq 2) -and ($page.totalElements -eq 3) -and ($page.totalPages -eq 2)) $r.Body
    Check-True "sorted by name ascending" ($page.content[0].originalFilename -eq "evil.txt") $r.Body

    $r = Invoke-Curl @("-H", $authA, "$api/files?size=2&page=1&sort=originalFilename,asc")
    Check-True "second page has 1 file" ((Json $r).content.Count -eq 1) $r.Body

    Check-Status "unknown sort field rejected (400)" 400 (Invoke-Curl @("-H", $authA, "$api/files?sort=passwordHash,asc"))
    Check-Status "size=1000 rejected (400)" 400 (Invoke-Curl @("-H", $authA, "$api/files?size=1000"))
    Check-Status "bad date rejected (400)" 400 (Invoke-Curl @("-H", $authA, "$api/files?from=yesterday"))

    Write-Host "== authorization ==" -ForegroundColor Cyan
    Check-Status "no token: list (401)" 401 (Invoke-Curl @("$api/files"))
    Check-Status "no token: download (401)" 401 (Invoke-Curl @("$api/files/$($file.id)/download"))
    Check-Status "other user: metadata (404)" 404 (Invoke-Curl @("-H", $authB, "$api/files/$($file.id)"))
    Check-Status "other user: download (404)" 404 (Invoke-Curl @("-H", $authB, "$api/files/$($file.id)/download"))
    Check-Status "other user: delete (404)" 404 (Invoke-Curl @("-X", "DELETE", "-H", $authB, "$api/files/$($file.id)"))
    $r = Invoke-Curl @("-H", $authB, "$api/files")
    Check-True "other user's list is empty" ((Json $r).totalElements -eq 0) $r.Body
    Check-Status "invalid id (400)" 400 (Invoke-Curl @("-H", $authA, "$api/files/not-a-uuid"))
    Check-Status "owner still has the file after the other user's delete attempt" 200 (Invoke-Curl @("-H", $authA, "$api/files/$($file.id)"))

    Write-Host "== delete ==" -ForegroundColor Cyan
    Check-Status "delete (204)" 204 (Invoke-Curl @("-X", "DELETE", "-H", $authA, "$api/files/$($file.id)"))
    Check-Status "deleted file: metadata (404)" 404 (Invoke-Curl @("-H", $authA, "$api/files/$($file.id)"))
    Check-Status "deleted file: download (404)" 404 (Invoke-Curl @("-H", $authA, "$api/files/$($file.id)/download"))
    Check-Status "delete twice (404)" 404 (Invoke-Curl @("-X", "DELETE", "-H", $authA, "$api/files/$($file.id)"))

    Write-Host "== API documentation ==" -ForegroundColor Cyan
    $r = Invoke-Curl @("$BaseUrl/v3/api-docs")
    Check-Status "OpenAPI document is served" 200 $r
    Check-True "document lists the file endpoints" ($r.Body -match "/api/v1/files/\{id\}/download")
    Check-Status "Swagger UI page is served" 200 (Invoke-Curl @("-L", "$BaseUrl/swagger-ui.html"))

    Write-Host "== no leftovers in the database ==" -ForegroundColor Cyan
    $leftover = & docker exec cloudsync-postgres psql -U cloudsync -d cloudsync -t -A -c "SELECT count(*) FROM file_metadata WHERE status <> 'ACTIVE';" 2>$null
    if ($LASTEXITCODE -eq 0) {
        Check-True "no UPLOADING or DELETING rows remain" ($leftover.Trim() -eq "0") "found: $leftover"
    }
    else {
        Write-Host "SKIP  database check (could not run docker exec)" -ForegroundColor Yellow
    }
}
finally {
    Remove-Item -Recurse -Force $work -ErrorAction SilentlyContinue
}

Write-Host ""
if ($script:failures -eq 0) { Write-Host "ALL CHECKS PASSED" -ForegroundColor Green; exit 0 }
else { Write-Host ("{0} CHECK(S) FAILED" -f $script:failures) -ForegroundColor Red; exit 1 }
