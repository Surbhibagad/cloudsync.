# CloudSync - advanced storage smoke test, Phase 5 (PowerShell 5.1 or later)
#
# Runs against a RUNNING application (mvn spring-boot:run) with PostgreSQL and MinIO up
# (docker compose up -d). Creates new users with random emails on every run.
# Uses curl.exe for uploads and "docker exec" to reach PostgreSQL (to set quotas and promote an admin).
#
# Usage:   powershell -ExecutionPolicy Bypass -File .\scripts\storage-smoke-test.ps1
#          ... -SkipLargeTest    skips the 150 MB streaming upload
#          ... -SkipOutageTest   skips stopping and restarting the MinIO container

param(
    [string]$BaseUrl = "http://localhost:8080",
    [string]$PostgresContainer = "cloudsync-postgres",
    [string]$MinioContainer = "cloudsync-minio",
    [string]$DbName = "cloudsync",
    [string]$DbUser = "cloudsync",
    [switch]$SkipLargeTest,
    [switch]$SkipOutageTest
)

$api = "$BaseUrl/api/v1"
$script:failures = 0
$work = Join-Path $env:TEMP ("cloudsync-storage-" + [guid]::NewGuid().ToString("N"))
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

function Login([string]$email, [string]$password) {
    $login = @{ email = $email; password = $password } | ConvertTo-Json
    return (Invoke-RestMethod -Method Post -Uri "$api/auth/login" -ContentType "application/json" -Body $login).accessToken
}

function New-User {
    $email = "smoke-storage-" + [guid]::NewGuid().ToString("N").Substring(0, 12) + "@example.com"
    $password = "correct-horse-battery"
    $reg = @{ name = "Storage Tester"; email = $email; password = $password } | ConvertTo-Json
    Invoke-RestMethod -Method Post -Uri "$api/auth/register" -ContentType "application/json" -Body $reg | Out-Null
    return [pscustomobject]@{ Email = $email; Password = $password; Token = (Login $email $password) }
}

function Invoke-Sql([string]$sql) {
    $out = & docker exec $PostgresContainer psql -U $DbUser -d $DbName -t -A -c $sql 2>&1
    return ($out | Out-String).Trim()
}

function Write-TextFile([string]$path, [int]$bytes, [string]$ch = "a") {
    [System.IO.File]::WriteAllText($path, ($ch * $bytes))
}

function Upload([string]$token, [string]$path) {
    return Invoke-Curl @("-H", "Authorization: Bearer $token", "-F", "file=@$path", "$api/files")
}

try {
    Write-Host "== setup: two users ==" -ForegroundColor Cyan
    $alice = New-User
    $bob = New-User
    $authA = "Authorization: Bearer $($alice.Token)"
    $authB = "Authorization: Bearer $($bob.Token)"

    # ------------------------------------------------------------------ duplicates
    Write-Host "== duplicate detection ==" -ForegroundColor Cyan
    $same = Join-Path $work "same.txt"
    [System.IO.File]::WriteAllText($same, "identical content " + [guid]::NewGuid())
    $expectedHash = (Get-FileHash -Algorithm SHA256 -Path $same).Hash.ToLower()

    $r1 = Upload $alice.Token $same
    Check-Status "first upload" 201 $r1
    $first = Json $r1
    Check-True "hash is SHA-256 of the content" ($first.sha256 -eq $expectedHash) "got $($first.sha256)"
    Check-True "first upload is not flagged as duplicate" ($first.duplicate -eq $false)

    $r2 = Upload $alice.Token $same
    Check-Status "second upload of the same content is still accepted" 201 $r2
    $second = Json $r2
    Check-True "second upload is flagged as duplicate" ($second.duplicate -eq $true)
    Check-True "duplicateOf points at the first file" ($second.duplicateOf -eq $first.id)

    $r3 = Upload $bob.Token $same
    Check-Status "another user uploads the same content" 201 $r3
    $third = Json $r3
    Check-True "other user's identical file is NOT flagged (no cross-user leak)" ($third.duplicate -eq $false -and -not $third.duplicateOf)

    $g = Invoke-Curl @("-H", $authA, "$api/files/duplicates")
    Check-Status "alice lists duplicate groups" 200 $g
    $groups = @(Json $g)
    Check-True "one group with two files" ($groups.Count -eq 1 -and $groups[0].fileCount -eq 2) $g.Body
    Check-True "group hash matches" ($groups[0].sha256 -eq $expectedHash)
    Check-True "wasted bytes equals one copy" ($groups[0].wastedBytes -eq $groups[0].sizeBytes)

    $g2 = Invoke-Curl @("-H", $authB, "$api/files/duplicates")
    Check-Status "bob lists duplicate groups" 200 $g2
    Check-True "bob sees no duplicates (his copy is alone in his account)" (@(Json $g2).Count -eq 0) $g2.Body

    # ------------------------------------------------------------------ usage
    Write-Host "== usage report ==" -ForegroundColor Cyan
    $u = Invoke-Curl @("-H", $authA, "$api/usage")
    Check-Status "usage" 200 $u
    $usage = Json $u
    Check-True "used bytes is two copies" ($usage.usedBytes -eq 2 * $first.sizeBytes) $u.Body
    Check-True "nothing reserved" ($usage.reservedBytes -eq 0)
    Check-True "default quota is 1 GiB" ($usage.quotaBytes -eq 1073741824)
    Check-True "available = quota - used" ($usage.availableBytes -eq ($usage.quotaBytes - $usage.usedBytes))
    Check-True "breakdown by content type present" (@($usage.byContentType).Count -ge 1)
    $noAuth = Invoke-Curl @("$api/usage")
    Check-Status "usage without a token" 401 $noAuth

    # ------------------------------------------------------------------ quota
    Write-Host "== quota ==" -ForegroundColor Cyan
    $q = New-User
    $authQ = "Authorization: Bearer $($q.Token)"
    Invoke-Sql "UPDATE users SET storage_quota_bytes = 1000 WHERE email = '$($q.Email)'" | Out-Null
    $small = Join-Path $work "small.txt";  Write-TextFile $small 600 "b"
    $other = Join-Path $work "other.txt";  Write-TextFile $other 600 "c"
    Check-Status "600 bytes fit in a 1000 byte quota" 201 (Upload $q.Token $small)
    $over = Upload $q.Token $other
    Check-Status "second 600 bytes exceed the quota" 422 $over
    Check-True "error code is QUOTA_EXCEEDED" ((Json $over).error.code -eq "QUOTA_EXCEEDED") $over.Body
    $qu = Json (Invoke-Curl @("-H", $authQ, "$api/usage"))
    Check-True "rejected upload left nothing reserved" ($qu.reservedBytes -eq 0 -and $qu.usedBytes -eq 600)

    # ------------------------------------------------------------------ concurrency
    Write-Host "== concurrent uploads against a small quota ==" -ForegroundColor Cyan
    $c = New-User
    $authC = "Authorization: Bearer $($c.Token)"
    Invoke-Sql "UPDATE users SET storage_quota_bytes = 1000000 WHERE email = '$($c.Email)'" | Out-Null
    $conc = Join-Path $work "conc.txt"; Write-TextFile $conc 300000 "d"
    $jobs = 1..8 | ForEach-Object {
        Start-Job -ScriptBlock {
            param($tok, $file, $url)
            & curl.exe -s -o NUL -w "%{http_code}" -H "Authorization: Bearer $tok" -F "file=@$file" $url
        } -ArgumentList $c.Token, $conc, "$api/files"
    }
    $codes = $jobs | Wait-Job | Receive-Job
    $jobs | Remove-Job
    $ok = @($codes | Where-Object { $_ -eq "201" }).Count
    $refused = @($codes | Where-Object { $_ -eq "422" }).Count
    Check-True "exactly 3 of 8 parallel uploads succeed (3 x 300 KB fit in 1 MB)" ($ok -eq 3) "codes: $($codes -join ',')"
    Check-True "the other 5 are refused with 422" ($refused -eq 5) "codes: $($codes -join ',')"
    $cu = Json (Invoke-Curl @("-H", $authC, "$api/usage"))
    Check-True "used bytes never exceeds the quota" ($cu.usedBytes -le 1000000 -and $cu.reservedBytes -eq 0) "used=$($cu.usedBytes) reserved=$($cu.reservedBytes)"

    # ------------------------------------------------------------------ streaming validation
    Write-Host "== streaming endpoint validation ==" -ForegroundColor Cyan
    $tiny = Join-Path $work "tiny.txt"; Write-TextFile $tiny 100 "e"
    $chunked = Invoke-Curl @("-X", "POST", "-H", $authA, "-H", "Content-Type: application/octet-stream",
        "-H", "Transfer-Encoding: chunked", "--data-binary", "@$tiny", "$api/files/stream?filename=chunked.txt")
    Check-Status "chunked body without Content-Length is refused" 400 $chunked
    $json = Invoke-Curl @("-X", "POST", "-H", $authA, "-H", "Content-Type: application/json",
        "--data-binary", "@$tiny", "$api/files/stream?filename=x.txt")
    Check-Status "wrong content type is refused" 415 $json
    $okStream = Invoke-Curl @("-X", "POST", "-H", $authA, "-H", "Content-Type: application/octet-stream",
        "-T", $tiny, "$api/files/stream?filename=streamed.txt")
    Check-Status "small streamed upload works" 201 $okStream

    # ------------------------------------------------------------------ large file
    if (-not $SkipLargeTest) {
        Write-Host "== large file (150 MB through the streaming endpoint) ==" -ForegroundColor Cyan
        $big = Join-Path $work "big.zip"
        $fs = [System.IO.File]::Create($big)
        $fs.SetLength(150MB)
        $fs.Position = 0
        $fs.Write([byte[]](0x50, 0x4B, 0x03, 0x04), 0, 4)
        $fs.Close()
        $bigHash = (Get-FileHash -Algorithm SHA256 -Path $big).Hash.ToLower()
        $bigUser = New-User
        $bigAuth = "Authorization: Bearer $($bigUser.Token)"
        $rb = Invoke-Curl @("-X", "POST", "-H", $bigAuth, "-H", "Content-Type: application/octet-stream",
            "-T", $big, "$api/files/stream?filename=big.zip")
        Check-Status "150 MB streamed upload" 201 $rb
        if ($rb.Status -eq 201) {
            $bf = Json $rb
            Check-True "server hash equals local hash" ($bf.sha256 -eq $bigHash) "server=$($bf.sha256) local=$bigHash"
            Check-True "size is exact" ($bf.sizeBytes -eq 150MB)
            $dl = Join-Path $work "big-download.zip"
            $rd = Invoke-Curl -CurlArgs @("-H", $bigAuth, "$api/files/$($bf.id)/download") -OutFile $dl
            Check-Status "download of the large file" 200 $rd
            $dlHash = (Get-FileHash -Algorithm SHA256 -Path $dl).Hash.ToLower()
            Check-True "downloaded bytes are identical" ($dlHash -eq $bigHash)
        }
        $formBig = Invoke-Curl @("-H", $bigAuth, "-F", "file=@$big", "$api/files")
        Check-Status "the same 150 MB through the form upload is refused (limit 100 MB)" 413 $formBig
    }

    # ------------------------------------------------------------------ outage
    if (-not $SkipOutageTest) {
        Write-Host "== storage outage and recovery ==" -ForegroundColor Cyan
        $o = New-User
        $authO = "Authorization: Bearer $($o.Token)"
        $outFile = Join-Path $work "outage.txt"; Write-TextFile $outFile 500 "f"
        & docker stop $MinioContainer | Out-Null
        try {
            $ro = Upload $o.Token $outFile
            Check-Status "upload while storage is down" 503 $ro
            Check-True "error message leaks no internals" ($ro.Body -notmatch "minio|9000|Exception")
        } finally {
            & docker start $MinioContainer | Out-Null
        }
        Start-Sleep -Seconds 5
        $ou = Json (Invoke-Curl @("-H", $authO, "$api/usage"))
        Check-True "failed upload holds no quota" ($ou.reservedBytes -eq 0 -and $ou.usedBytes -eq 0) "used=$($ou.usedBytes) reserved=$($ou.reservedBytes)"
        $ol = Json (Invoke-Curl @("-H", $authO, "$api/files"))
        Check-True "failed upload is not listed" (@($ol.content).Count -eq 0)
        Check-Status "uploads work again after recovery" 201 (Upload $o.Token $outFile)
    }

    # ------------------------------------------------------------------ reconciliation
    Write-Host "== reconciliation (admin) ==" -ForegroundColor Cyan
    $plainReconcile = Invoke-Curl @("-X", "POST", "-H", $authA, "$api/admin/reconcile")
    Check-Status "ordinary user cannot reconcile" 403 $plainReconcile
    $adm = New-User
    Invoke-Sql "UPDATE users SET role = 'ADMIN' WHERE email = '$($adm.Email)'" | Out-Null
    $admToken = Login $adm.Email $adm.Password
    $admAuth = "Authorization: Bearer $admToken"
    $orph = Join-Path $work "orph.txt"; Write-TextFile $orph 200 "g"
    $ro2 = Upload $adm.Token $orph
    Check-Status "admin uploads a file" 201 $ro2
    $orphId = (Json $ro2).id
    Invoke-Sql "DELETE FROM file_metadata WHERE id = '$orphId'" | Out-Null
    $rec = Invoke-Curl @("-X", "POST", "-H", $admAuth, "$api/admin/reconcile")
    Check-Status "admin reconcile" 200 $rec
    if ($rec.Status -eq 200) {
        $rep = Json $rec
        Check-True "the object without a record is found as an orphan" (($rep.orphansWithinGrace + $rep.orphansFound) -ge 1) $rec.Body
        Check-True "a young orphan is NOT deleted (grace period)" ($rep.orphansWithinGrace -ge 1) $rec.Body
    }
}
finally {
    Remove-Item -Recurse -Force $work -ErrorAction SilentlyContinue
}

Write-Host ""
if ($script:failures -eq 0) { Write-Host "ALL CHECKS PASSED" -ForegroundColor Green; exit 0 }
else { Write-Host ("{0} CHECK(S) FAILED" -f $script:failures) -ForegroundColor Red; exit 1 }
