#!/usr/bin/env bash
# End-to-end check of a RUNNING stack over real HTTP (used by CI against the Docker Compose stack, and
# usable by hand on Linux/macOS). Registers a user, logs in, uploads, downloads, checks isolation and deletes.
#   scripts/ci-smoke.sh http://127.0.0.1:8080
set -euo pipefail

BASE="${1:-http://127.0.0.1:8080}"
fail() { echo "FAIL: $*" >&2; exit 1; }
pass() { echo "ok:   $*"; }
status_of() { curl -s -o /dev/null -w '%{http_code}' "$@"; }
json_field() { python3 -c "import sys,json; print(json.load(sys.stdin)$1)"; }

# 1. The application must be live and both dependencies must be UP
for i in $(seq 1 60); do
  [ "$(status_of "$BASE/api/v1/health")" = "200" ] && break
  sleep 2
  [ "$i" = "60" ] && fail "application did not become live"
done
pass "liveness endpoint"
deps="$(curl -s "$BASE/api/v1/health/dependencies")"
[ "$(echo "$deps" | json_field "['database']")" = "UP" ] || fail "database not UP: $deps"
[ "$(echo "$deps" | json_field "['storage']")" = "UP" ] || fail "storage not UP: $deps"
pass "database and storage are UP"

# 2. The static frontend is served and protected endpoints are closed
[ "$(status_of "$BASE/login.html")" = "200" ] || fail "login page not served"
[ "$(status_of "$BASE/api/v1/files")" = "401" ] || fail "files endpoint is not protected"
[ "$(status_of "$BASE/api/v1/admin/reconcile" -X POST)" = "401" ] || fail "admin endpoint is not protected"
pass "frontend served, protected endpoints answer 401"

# 3. Two users: register, login
PASS="Ci-smoke-$(date +%s)-Aa1!"
reg() { curl -s -o /dev/null -w '%{http_code}' -X POST "$BASE/api/v1/auth/register" -H 'Content-Type: application/json' \
  -d "{\"name\":\"CI $1\",\"email\":\"$2\",\"password\":\"$PASS\"}"; }
login() { curl -s -X POST "$BASE/api/v1/auth/login" -H 'Content-Type: application/json' \
  -d "{\"email\":\"$1\",\"password\":\"$PASS\"}" | json_field "['accessToken']"; }
A="ci-a-$(date +%s)@example.com"; B="ci-b-$(date +%s)@example.com"
[ "$(reg A "$A")" = "201" ] || fail "register A"
[ "$(reg B "$B")" = "201" ] || fail "register B"
TA="$(login "$A")"; TB="$(login "$B")"
pass "register and login"

# 4. Upload, download, byte-for-byte comparison
F="$(mktemp)"; D="$(mktemp)"; trap 'rm -f "$F" "$D"' EXIT
head -c 200000 /dev/urandom | base64 > "$F"
mv "$F" "$F.txt"; F="$F.txt"
resp="$(curl -s -X POST "$BASE/api/v1/files" -H "Authorization: Bearer $TA" -F "file=@$F;filename=ci-smoke.txt")"
ID="$(echo "$resp" | json_field "['id']")"
[ -n "$ID" ] || fail "upload failed: $resp"
curl -s -o "$D" -H "Authorization: Bearer $TA" "$BASE/api/v1/files/$ID/download"
cmp -s "$F" "$D" || fail "downloaded bytes differ from the uploaded file"
pass "upload and byte-exact download"

# 5. User isolation over the deployed stack
[ "$(status_of -H "Authorization: Bearer $TB" "$BASE/api/v1/files/$ID")" = "404" ] || fail "user B can see user A's file"
[ "$(status_of -H "Authorization: Bearer $TB" "$BASE/api/v1/files/$ID/download")" = "404" ] || fail "user B can download user A's file"
[ "$(status_of -X DELETE -H "Authorization: Bearer $TB" "$BASE/api/v1/files/$ID")" = "404" ] || fail "user B can delete user A's file"
pass "user isolation"

# 6. Delete
[ "$(status_of -X DELETE -H "Authorization: Bearer $TA" "$BASE/api/v1/files/$ID")" = "204" ] || fail "delete"
[ "$(status_of -H "Authorization: Bearer $TA" "$BASE/api/v1/files/$ID")" = "404" ] || fail "file still visible after delete"
pass "delete"

echo "ALL SMOKE CHECKS PASSED"
