"""
Browser test of the whole user journey: register -> dashboard -> upload -> search/filter -> details -> download
-> delete -> profile -> sign out, plus error states, the cookie rules and the mobile layout.

It runs against frontend-tests/mock-server.js (a stand-in for the backend), NOT the real Spring application.
Usage:  node frontend-tests/mock-server.js 8099 &   then   python3 frontend-tests/journey_test.py [base_url] [shots_dir]
"""
import base64, hashlib, json, os, re, sys, tempfile, time, urllib.request
from playwright.sync_api import sync_playwright, expect

BASE = sys.argv[1] if len(sys.argv) > 1 else "http://localhost:8099"
SHOTS = sys.argv[2] if len(sys.argv) > 2 else None
failures = []
console_problems = []

def check(name, cond, detail=""):
    print(("PASS  " if cond else "FAIL  ") + name + ("" if cond else f"   [{detail}]"))
    if not cond:
        failures.append(name)

def shot(page, name):
    if SHOTS:
        os.makedirs(SHOTS, exist_ok=True)
        page.screenshot(path=os.path.join(SHOTS, name + ".png"), full_page=True)

PNG = base64.b64decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg==")
tmp = tempfile.mkdtemp()
def make(name, data):
    p = os.path.join(tmp, name)
    open(p, "wb").write(data)
    return p

notes = make("notes.txt", b"hello cloudsync notes " + os.urandom(8).hex().encode())
notes_copy = make("notes-copy.txt", open(notes, "rb").read())
picture = make("picture.png", PNG)
report = make("report.pdf", b"%PDF-1.4 fake report " + os.urandom(4).hex().encode())
evil = make("setup.exe", b"MZ nope")
email = f"journey-{int(time.time())}@example.com"
password = "correct-horse-battery"

with sync_playwright() as pw:
    browser = pw.chromium.launch()
    ctx = browser.new_context(viewport={"width": 1280, "height": 800}, accept_downloads=True)
    page = ctx.new_page()
    page.on("console", lambda m: console_problems.append(m.text) if m.type in ("error", "warning") else None)
    page.on("pageerror", lambda e: console_problems.append("pageerror: " + str(e)))

    # ---------------------------------------------------------- 1. unauthenticated access
    print("== access without a session ==")
    page.goto(BASE + "/index.html")
    page.wait_for_url(re.compile(r"login\.html"))
    check("dashboard redirects to sign in", "login.html" in page.url and "expired=1" in page.url, page.url)
    check("expired notice shown", page.get_by_text("Your session ended").is_visible())
    shot(page, "01-login")

    # ---------------------------------------------------------- 2. register validation
    print("== registration ==")
    page.goto(BASE + "/register.html")
    page.get_by_role("button", name="Create account").click()
    check("empty form shows field errors", page.locator("#name-error").is_visible() and page.locator("#email-error").is_visible())
    check("focus moves to first invalid field", page.evaluate("document.activeElement.id") == "name")
    check("invalid field is marked aria-invalid", page.locator("#name").get_attribute("aria-invalid") == "true")
    page.fill("#name", "Test User"); page.fill("#email", "not-an-email"); page.fill("#password", "short"); page.fill("#confirm", "other")
    page.get_by_role("button", name="Create account").click()
    check("bad email message", "valid email" in page.locator("#email-error").inner_text())
    check("short password message", "at least 10" in page.locator("#password-error").inner_text())
    page.fill("#email", email); page.fill("#password", password); page.fill("#confirm", password + "x")
    page.get_by_role("button", name="Create account").click()
    check("mismatch message", "do not match" in page.locator("#confirm-error").inner_text())
    page.click("#toggle-password")
    check("show password toggles the field type", page.locator("#password").get_attribute("type") == "text")
    shot(page, "02-register")
    page.fill("#confirm", password)
    page.get_by_role("button", name="Create account").click()
    page.wait_for_url(re.compile(r"index\.html|/$"))
    check("registration signs in and opens the dashboard", page.get_by_role("heading", name="Welcome back, Test").is_visible())

    # ---------------------------------------------------------- 3. where the session lives
    print("== session storage rules ==")
    cookies = [c for c in ctx.cookies() if c["name"] == "cloudsync_session"]
    check("session cookie exists", len(cookies) == 1)
    check("cookie is HttpOnly", cookies and cookies[0]["httpOnly"] is True)
    check("cookie is SameSite=Strict", cookies and cookies[0]["sameSite"] == "Strict")
    check("cookie limited to /api", cookies and cookies[0]["path"] == "/api")
    check("JavaScript cannot see the cookie", "cloudsync_session" not in page.evaluate("document.cookie"))
    check("localStorage is empty", page.evaluate("localStorage.length") == 0)
    check("sessionStorage is empty", page.evaluate("sessionStorage.length") == 0)
    token = cookies[0]["value"] if cookies else "?"
    check("token appears nowhere in localStorage/sessionStorage/DOM",
          token not in json.dumps(page.evaluate("[JSON.stringify(localStorage), JSON.stringify(sessionStorage), document.documentElement.outerHTML]")))

    # ---------------------------------------------------------- 4. empty dashboard
    print("== dashboard (empty) ==")
    check("empty state invites an upload", page.get_by_role("heading", name="No files yet").is_visible())
    check("sidebar has the four sections", page.locator(".nav-link").count() == 4)
    check("current page marked in nav", page.locator('.nav-link[aria-current="page"]').inner_text().strip() == "Dashboard")
    check("sidebar meter present", page.locator(".side-meter [role=progressbar]").count() == 1)
    shot(page, "03-dashboard-empty")

    # ---------------------------------------------------------- 5. upload
    print("== upload ==")
    page.goto(BASE + "/upload.html")
    page.set_input_files("#file-input", [notes, picture, report])
    expect(page.locator(".queue-item[data-state=done]")).to_have_count(3, timeout=10000)
    check("three files uploaded", True)
    page.set_input_files("#file-input", [notes_copy])
    expect(page.locator(".queue-item[data-state=done]")).to_have_count(4, timeout=10000)
    check("identical content flagged as duplicate", page.locator(".badge-warn", has_text="Duplicate").count() == 1)
    page.set_input_files("#file-input", [evil])
    expect(page.locator(".queue-item[data-state=error]")).to_have_count(1)
    check("disallowed type refused with a clear message", "not allowed" in page.locator(".queue-status-error").inner_text())
    check("summary announces the result", "4 uploaded" in page.locator("[role=status]").first.inner_text() or "failed" in page.locator("[role=status]").first.inner_text())
    shot(page, "04-upload")
    page.locator(".queue-item[data-state=error] button").click()
    check("failed item can be dismissed", page.locator(".queue-item[data-state=error]").count() == 0)

    # ---------------------------------------------------------- 6. dashboard with data
    print("== dashboard (with files) ==")
    page.goto(BASE + "/index.html")
    expect(page.locator("#stat-files")).to_have_text("4")
    check("total files shown", page.locator("#stat-files").inner_text() == "4")
    check("recent uploads listed", page.locator("tbody tr").count() == 4)
    check("duplicate space reported", page.get_by_text("Space used by duplicate copies").locator("xpath=following-sibling::*").inner_text() not in ("None", "-"))
    check("type legend links to filtered list", page.locator('a.legend-item[href="files.html?type=image"]').count() == 1)
    check("composition bar has segments", page.locator(".meter-seg").count() >= 2)
    shot(page, "05-dashboard")

    # ---------------------------------------------------------- 7. my files: search, filter, sort
    print("== my files ==")
    page.locator('a.legend-item[href="files.html?type=image"]').click()
    page.wait_for_url(re.compile(r"files\.html\?type=image"))
    expect(page.locator("tbody tr")).to_have_count(1)
    check("legend link filters by images", "picture.png" in page.locator("tbody").inner_text())
    check("filter chip is pressed", page.get_by_role("button", name="Images").get_attribute("aria-pressed") == "true")
    page.get_by_role("button", name="All files").click()
    expect(page.locator("tbody tr")).to_have_count(4)
    page.fill("#file-search", "notes")
    expect(page.locator("tbody tr")).to_have_count(2)
    check("search by name", "q=notes" in page.url)
    page.fill("#file-search", "zzz-no-match")
    expect(page.get_by_role("heading", name="No files match")).to_be_visible()
    check("no-match state offers to clear", page.get_by_role("button", name="Clear filters").is_visible())
    page.get_by_role("button", name="Clear filters").click()
    expect(page.locator("tbody tr")).to_have_count(4)
    page.select_option("#sort", "originalFilename,asc")
    expect(page.locator("tbody tr").first).to_contain_text("notes-copy.txt")
    names = page.locator("tbody .file-name").all_inner_texts()
    check("sort by name A to Z", names == sorted(names), str(names))
    shot(page, "06-files")

    # ---------------------------------------------------------- 8. delete with confirmation
    print("== delete confirmation ==")
    page.get_by_role("button", name="Delete notes-copy.txt").click()
    dialog = page.get_by_role("dialog")
    check("confirmation dialog appears", dialog.is_visible())
    check("dialog names the file", "notes-copy.txt" in dialog.inner_text())
    check("safe choice (Cancel) has focus", page.evaluate("document.activeElement.textContent") == "Cancel")
    shot(page, "07-confirm")
    page.get_by_role("button", name="Cancel").click()
    check("cancel keeps the file", page.locator("tbody tr").count() == 4)
    page.get_by_role("button", name="Delete notes-copy.txt").click()
    page.keyboard.press("Escape")
    expect(page.locator("dialog")).to_have_count(0)
    check("Escape closes the dialog and keeps the file", page.locator("tbody tr").count() == 4)
    page.get_by_role("button", name="Delete notes-copy.txt").click()
    page.get_by_role("button", name="Delete file").click()
    expect(page.locator("tbody tr")).to_have_count(3)
    check("confirmed delete removes the file", "notes-copy.txt" not in page.locator("tbody").inner_text())
    check("toast confirms", page.get_by_text("File deleted").is_visible())

    # ---------------------------------------------------------- 9. details and download
    print("== file details and download ==")
    page.get_by_role("link", name="picture.png").first.click()
    page.wait_for_url(re.compile(r"file\.html\?id="))
    expect(page.get_by_role("heading", name="picture.png")).to_be_visible()
    check("SHA-256 shown and correct", hashlib.sha256(PNG).hexdigest() in page.locator("code").first.inner_text())
    check("image preview renders", page.locator(".preview img").evaluate("i => i.complete && i.naturalWidth > 0"))
    check("size shown with exact bytes", f"{len(PNG)} bytes" in page.locator(".dl").inner_text())
    shot(page, "08-details")
    with page.expect_download() as dl:
        page.get_by_role("link", name="Download").first.click()
    d = dl.value
    path = d.path()
    check("download keeps the file name", d.suggested_filename == "picture.png", d.suggested_filename)
    check("downloaded bytes are identical", open(path, "rb").read() == PNG)
    page.goto(BASE + "/file.html?id=not-a-uuid")
    expect(page.get_by_role("heading", name="File not found")).to_be_visible()
    check("invalid id shows a clear state", True)
    page.goto(BASE + "/file.html?id=00000000-0000-4000-8000-000000000000")
    expect(page.get_by_role("heading", name="File not found")).to_be_visible()
    check("unknown id shows a clear state", True)

    # ---------------------------------------------------------- 10. duplicate notice on details
    print("== duplicate notice ==")
    page.goto(BASE + "/upload.html")
    page.set_input_files("#file-input", [notes_copy])
    expect(page.locator(".queue-item[data-state=done]")).to_have_count(1, timeout=10000)
    page.goto(BASE + "/files.html?q=notes.txt")
    page.get_by_role("link", name="notes.txt", exact=True).first.click()
    expect(page.get_by_role("heading", name="notes.txt")).to_be_visible()
    check("details page warns about identical copies", page.get_by_text("other copy of this file").is_visible())
    check("warning links to the other copy", page.locator(".alert a", has_text="notes-copy.txt").count() == 1)
    shot(page, "08b-details-duplicate")

    # ---------------------------------------------------------- 11. quota and large file
    print("== quota and large files ==")
    page.goto(BASE + "/upload.html")
    page.evaluate("fetch('/api/v1/__quota?bytes=200', {method:'POST', headers:{'X-Requested-With':'CloudSync'}})")
    page.reload()
    page.set_input_files("#file-input", [make("big-for-quota.txt", b"x" * 500)])
    expect(page.locator(".queue-item[data-state=error]")).to_have_count(1)
    check("over-quota upload explained", "Not enough space" in page.locator(".queue-status-error").inner_text() or "quota" in page.locator(".queue-status-error").inner_text().lower())
    page.evaluate("fetch('/api/v1/__quota?bytes=2000000000', {method:'POST', headers:{'X-Requested-With':'CloudSync'}})")
    page.reload()
    big = make("backup.zip", b"PK\x03\x04" + b"\0" * (101 * 1024 * 1024))
    page.set_input_files("#file-input", [big])
    expect(page.locator(".queue-item[data-state=done]")).to_have_count(1, timeout=60000)
    log = json.load(urllib.request.urlopen(BASE + "/__log"))
    check("file over 100 MB used the streaming endpoint", any(e["path"] == "/files/stream" for e in log))
    check("small files used the form endpoint", any(e["path"] == "/files" and e["method"] == "POST" for e in log))
    page.reload()

    # ---------------------------------------------------------- 12. error states
    print("== error and loading states ==")
    page.goto(BASE + "/files.html")
    expect(page.locator("tbody tr").first).to_be_visible()
    handler = lambda route: route.fulfill(status=500, content_type="application/json",
        body=json.dumps({"success": False, "error": {"code": "INTERNAL_ERROR", "message": "Unexpected error", "details": []}}))
    page.route("**/api/v1/files?*", handler)
    page.reload()
    expect(page.get_by_role("heading", name="Cannot load your files")).to_be_visible()
    check("server error shows retry", page.get_by_role("button", name="Try again").is_visible())
    page.unroute("**/api/v1/files?*", handler)
    page.get_by_role("button", name="Try again").click()
    expect(page.locator("tbody tr").first).to_be_visible()
    check("retry recovers", True)
    page.route("**/api/v1/files?*", lambda r: r.abort())
    page.reload()
    expect(page.get_by_text("Cannot reach the server")).to_be_visible()
    check("network failure message", True)
    page.unroute("**/api/v1/files?*")

    # ---------------------------------------------------------- 13. profile and sign out
    print("== profile and sign out ==")
    page.goto(BASE + "/profile.html")
    expect(page.get_by_role("heading", name="Profile")).to_be_visible()
    check("profile shows email", email in page.locator(".dl").first.inner_text())
    check("profile shows storage", page.get_by_role("heading", name="Storage").is_visible())
    shot(page, "09-profile")
    page.get_by_role("button", name="Sign out").last.click()
    page.wait_for_url(re.compile(r"login\.html"))
    check("sign out returns to sign in", "login.html" in page.url)
    check("cookie removed after sign out", not [c for c in ctx.cookies() if c["name"] == "cloudsync_session"])
    page.goto(BASE + "/files.html")
    page.wait_for_url(re.compile(r"login\.html"))
    check("protected page redirects after sign out", "next=files.html" in page.url, page.url)

    # ---------------------------------------------------------- 14. sign in
    print("== sign in ==")
    page.fill("#email", email); page.fill("#password", "wrong-password-here")
    page.get_by_role("button", name="Sign in").click()
    expect(page.get_by_role("alert")).to_be_visible()
    check("wrong password shows one generic error", "incorrect" in page.get_by_role("alert").inner_text())
    check("password field cleared and focused", page.locator("#password").input_value() == "" and page.evaluate("document.activeElement.id") == "password")
    page.fill("#password", password)
    page.get_by_role("button", name="Sign in").click()
    page.wait_for_url(re.compile(r"files\.html"))
    check("sign in returns to the page that was requested", "files.html" in page.url)
    page.goto(BASE + "/login.html?next=https://evil.example/")
    page.wait_for_url(lambda url: "login.html" not in url)
    check("already signed in skips the form, ignores external next", page.url.rstrip("/").endswith("index.html") and "evil" not in page.url, page.url)

    # ---------------------------------------------------------- 15. CSRF rule as seen from the browser
    print("== CSRF header rule ==")
    status = page.evaluate("fetch('/api/v1/auth/logout', {method:'POST'}).then(r => r.status)")
    check("cookie request without the header is refused", status == 403, status)

    # ---------------------------------------------------------- 16. mobile
    print("== mobile layout ==")
    mobile = browser.new_context(viewport={"width": 390, "height": 800}, accept_downloads=True)
    mp = mobile.new_page()
    mp.on("console", lambda m: console_problems.append("mobile: " + m.text) if m.type in ("error", "warning") else None)
    mp.goto(BASE + "/login.html")
    mp.fill("#email", email); mp.fill("#password", password)
    mp.get_by_role("button", name="Sign in").click()
    mp.wait_for_url(re.compile(r"index\.html|/$"))
    expect(mp.get_by_role("heading", name=re.compile("Welcome back"))).to_be_visible()
    check("sidebar hidden on a phone", not mp.locator("#sidebar").is_visible())
    check("menu button visible", mp.get_by_role("button", name="Open menu").is_visible())
    check("no horizontal scrolling on dashboard", mp.evaluate("document.documentElement.scrollWidth <= window.innerWidth"))
    mp.get_by_role("button", name="Open menu").click()
    expect(mp.locator("#sidebar")).to_be_visible()
    mp.wait_for_timeout(400)   # let the slide-in animation finish before looking
    check("menu opens", mp.get_by_role("button", name="Close menu").get_attribute("aria-expanded") == "true")
    check("focus moves into the menu", mp.evaluate("document.getElementById('sidebar').contains(document.activeElement)"))
    shot(mp, "10-mobile-menu")
    mp.keyboard.press("Escape")
    expect(mp.locator("#sidebar")).to_be_hidden()
    check("Escape closes the menu", True)
    check("focus returns to the menu button", mp.evaluate("document.activeElement.getAttribute('aria-controls')") == "sidebar")
    mp.goto(BASE + "/files.html")
    expect(mp.locator("tbody tr").first).to_be_visible()
    check("no horizontal scrolling on files", mp.evaluate("document.documentElement.scrollWidth <= window.innerWidth"))
    shot(mp, "11-mobile-files")
    mobile.close()

    # ---------------------------------------------------------- 17. keyboard focus visible and console
    page.goto(BASE + "/files.html")
    page.keyboard.press("Tab")
    check("skip link is first in tab order", page.evaluate("document.activeElement.className") == "skip-link")
    browser.close()

print()
print("Console problems (includes any Content-Security-Policy violation):", console_problems or "none")
# The deliberate 4xx/5xx and aborted requests above also log 'Failed to load resource' lines; anything else is a real problem.
real = [c for c in console_problems if "Failed to load resource" not in c and "net::ERR_FAILED" not in c]
check("no unexpected console errors or CSP violations", not real, str(real))
print()
print("ALL CHECKS PASSED" if not failures else f"{len(failures)} CHECK(S) FAILED: {failures}")
sys.exit(1 if failures else 0)
