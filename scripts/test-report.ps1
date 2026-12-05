# Builds a test report from the XML files that Maven wrote. It only READS results that really exist:
# nothing is estimated, and a missing folder is reported as "no results", never as a pass.
#
#   mvn verify            (writes target\surefire-reports and target\failsafe-reports)
#   powershell -ExecutionPolicy Bypass -File scripts\test-report.ps1
#
# Output: console summary + target\test-report.md
$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$groups = @(
    @{ Name = "Unit tests (surefire, mvn test)";            Dir = Join-Path $root "target\surefire-reports" },
    @{ Name = "Integration tests (failsafe, mvn verify)";   Dir = Join-Path $root "target\failsafe-reports" }
)

$lines = New-Object System.Collections.Generic.List[string]
$lines.Add("# CloudSync test report")
$lines.Add("")
$lines.Add("Generated: " + (Get-Date -Format "yyyy-MM-dd HH:mm:ss") + " (read from the XML files Maven wrote)")
$lines.Add("")
$anyFailure = $false
$anyResults = $false

foreach ($g in $groups) {
    $lines.Add("## " + $g.Name)
    $lines.Add("")
    $files = @()
    if (Test-Path $g.Dir) { $files = @(Get-ChildItem -Path $g.Dir -Filter "TEST-*.xml") }
    if ($files.Count -eq 0) {
        $lines.Add("No result files found in ``" + $g.Dir + "``. These tests have NOT been run.")
        $lines.Add("")
        continue
    }
    $anyResults = $true
    $rows = @()
    foreach ($f in $files) {
        [xml]$xml = Get-Content -Path $f.FullName -Raw
        $s = $xml.testsuite
        $rows += [pscustomobject]@{
            Class    = $s.name -replace '^com\.cloudsync\.', ''
            Tests    = [int]$s.tests
            Failed   = [int]$s.failures
            Errors   = [int]$s.errors
            Skipped  = [int]$s.skipped
            Seconds  = [double]::Parse($s.time, [Globalization.CultureInfo]::InvariantCulture)
        }
        foreach ($tc in $s.testcase) {
            if ($tc.failure -or $tc.error) {
                $anyFailure = $true
                $msg = if ($tc.failure) { $tc.failure.message } else { $tc.error.message }
                $lines.Add("- FAILED: " + $s.name + " > " + $tc.name + " : " + ($msg -replace "\s+", " "))
            }
        }
    }
    $rows = $rows | Sort-Object Class
    $t = ($rows | Measure-Object Tests -Sum).Sum
    $fl = ($rows | Measure-Object Failed -Sum).Sum
    $er = ($rows | Measure-Object Errors -Sum).Sum
    $sk = ($rows | Measure-Object Skipped -Sum).Sum
    $passed = $t - $fl - $er - $sk
    $lines.Add("")
    $lines.Add("| Class | Tests | Failed | Errors | Skipped | Seconds |")
    $lines.Add("|---|---:|---:|---:|---:|---:|")
    foreach ($r in $rows) {
        $lines.Add("| " + $r.Class + " | " + $r.Tests + " | " + $r.Failed + " | " + $r.Errors + " | " + $r.Skipped + " | " + ("{0:N1}" -f $r.Seconds) + " |")
    }
    $lines.Add("| **Total** | **$t** | **$fl** | **$er** | **$sk** | |")
    $lines.Add("")
    $lines.Add("Passed: $passed, failed: $fl, errors: $er, skipped: $sk.")
    if ($sk -gt 0) {
        $lines.Add("")
        $lines.Add("**$sk test(s) were SKIPPED, not passed** (for example integration tests when Docker is not running).")
    }
    $lines.Add("")
}

# JaCoCo line coverage, if the report exists
$jacoco = Join-Path $root "target\site\jacoco\jacoco.csv"
if (Test-Path $jacoco) {
    $csv = Import-Csv $jacoco
    $missed = ($csv | Measure-Object LINE_MISSED -Sum).Sum
    $covered = ($csv | Measure-Object LINE_COVERED -Sum).Sum
    $lines.Add("## Line coverage (JaCoCo)")
    $lines.Add("")
    $lines.Add(("{0:N1}% of lines covered ({1} of {2})." -f (100.0 * $covered / ($covered + $missed)), $covered, ($covered + $missed)))
    $lines.Add("")
    $lines.Add("HTML report: target\site\jacoco\index.html")
} else {
    $lines.Add("## Line coverage (JaCoCo)")
    $lines.Add("")
    $lines.Add("No coverage data found (run ``mvn verify``).")
}

$out = Join-Path $root "target\test-report.md"
New-Item -ItemType Directory -Force -Path (Split-Path $out) | Out-Null
Set-Content -Path $out -Value $lines -Encoding UTF8
$lines | ForEach-Object { Write-Host $_ }
Write-Host ""
Write-Host ("Report written to " + $out)
if (-not $anyResults) { Write-Host "NO RESULTS FOUND - nothing has been run yet."; exit 2 }
if ($anyFailure) { Write-Host "RESULT: FAILURES PRESENT"; exit 1 }
Write-Host "RESULT: no failures in the files above"
