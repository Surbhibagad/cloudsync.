"""
Automated accessibility scan (axe-core) of every page, in light and dark colour schemes.
Needs the mock server running and axe-core installed:  npm install axe-core   (then pass its path)
Usage:  python3 frontend-tests/a11y_scan.py <path-to>/axe.min.js [base_url]
Automated tools find roughly a third of accessibility problems (contrast, names, roles, labels). Keyboard and
screen-reader behaviour still needs a manual pass; see README.
"""
import base64, os, re, sys, tempfile, time
from playwright.sync_api import sync_playwright, expect

AXE = open(sys.argv[1]).read()
BASE = sys.argv[2] if len(sys.argv) > 2 else "http://localhost:8099"
PNG = base64.b64decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg==")
tmp = tempfile.mkdtemp()
def make(name, data):
    p = os.path.join(tmp, name); open(p, "wb").write(data); return p
notes = make("notes.txt", b"alpha"); copy = make("notes-copy.txt", b"alpha"); pic = make("picture.png", PNG)
email = f"a11y-{int(time.time())}@example.com"; password = "correct-horse-battery"
total = 0

def scan(page, label):
    global total
    page.evaluate(AXE)
    result = page.evaluate("axe.run(document, {runOnly: {type: 'tag', values: ['wcag2a','wcag2aa','wcag21a','wcag21aa','best-practice']}})")
    violations = result["violations"]
    print(f"{'PASS' if not violations else 'FAIL'}  {label}  ({len(violations)} violation(s))")
    for v in violations:
        total += 1
        print(f"      [{v['impact']}] {v['id']}: {v['help']}")
        for n in v["nodes"][:3]:
            print(f"         {n['target']}  {n.get('failureSummary','').splitlines()[1] if n.get('failureSummary') else ''}")

with sync_playwright() as pw:
    browser = pw.chromium.launch()
    for scheme in ("light", "dark"):
        ctx = browser.new_context(viewport={"width": 1280, "height": 900}, color_scheme=scheme)
        page = ctx.new_page()
        page.goto(BASE + "/login.html"); scan(page, f"login ({scheme})")
        page.goto(BASE + "/register.html"); scan(page, f"register ({scheme})")
        page.click("#submit"); scan(page, f"register with errors ({scheme})")
        page.fill("#name", "A Tester"); page.fill("#email", scheme + "-" + email); page.fill("#password", password); page.fill("#confirm", password)
        page.click("#submit"); page.wait_for_url(lambda u: "register.html" not in u)
        expect(page.get_by_role("heading", name=re.compile("Welcome back"))).to_be_visible()
        scan(page, f"dashboard empty ({scheme})")
        page.goto(BASE + "/upload.html")
        page.set_input_files("#file-input", [notes, copy, pic])
        expect(page.locator(".queue-item[data-state=done]")).to_have_count(3, timeout=10000)
        scan(page, f"upload with results ({scheme})")
        page.goto(BASE + "/index.html"); expect(page.locator("#stat-files")).to_have_text("3"); scan(page, f"dashboard with files ({scheme})")
        page.goto(BASE + "/files.html"); expect(page.locator("tbody tr").first).to_be_visible(); scan(page, f"my files ({scheme})")
        page.get_by_role("button", name="Delete notes.txt").click(); scan(page, f"delete dialog ({scheme})"); page.get_by_role("button", name="Cancel").click()
        page.get_by_role("link", name="picture.png").first.click(); expect(page.get_by_role("heading", name="picture.png")).to_be_visible()
        scan(page, f"file details ({scheme})")
        page.goto(BASE + "/profile.html"); expect(page.get_by_role("heading", name="Storage")).to_be_visible(); scan(page, f"profile ({scheme})")
        ctx.close()
    browser.close()
print("\nNo automated accessibility violations" if total == 0 else f"\n{total} violation(s)")
sys.exit(1 if total else 0)
