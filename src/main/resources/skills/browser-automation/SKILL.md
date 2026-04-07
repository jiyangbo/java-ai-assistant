---
name: browser-automation
description: "Control a real browser to interact with web pages: click buttons, fill forms, login, scrape JavaScript-rendered content, take screenshots, handle SPAs. Use when: page requires JavaScript rendering, needs login/authentication, requires clicking/typing interactions, or fetch_page returns empty/incomplete content. NOT for: static HTML pages (use web-search), REST APIs (use http-fetch)."
---

# Browser Automation Skill

## When to Use

USE this skill when:
- Page content is rendered by JavaScript (React/Vue/Angular SPA)
- Need to log in before accessing content
- Need to click buttons, fill forms, or interact with UI
- `fetch_page` returns empty or incomplete content
- Need to take screenshots
- Handling infinite scroll, pagination with JS

## Tool Priority
1. Try `fetch_page` first — fastest, no dependencies
2. If that fails or returns empty → use this skill (Playwright)

---

## IMPORTANT: Timeout
Browser operations are slow. **Always set timeoutSec=120** (or higher) when calling exec:
```
exec(command="...", timeoutSec=120)
```

## Setup (first time)

```bash
# Check if playwright is available
exec(command="python3 -c \"import playwright; print('ok')\" 2>&1", timeoutSec=10)

# Install if missing (takes 1-3 minutes — use timeoutSec=180)
exec(command="pip install playwright -q && python3 -m playwright install chromium 2>&1 | tail -5", timeoutSec=180)
```

> **Docker sandbox note**: If running in Docker mode, use the Playwright image:
> Set `A.sandbox-docker-image=mcr.microsoft.com/playwright/python:v1.44.0` in application.yml.
> In that image, Playwright + Chromium are pre-installed — no setup needed.

---

## Quick Patterns

### Scrape JavaScript-rendered page
```python
exec(command="""python3 -c "
from playwright.sync_api import sync_playwright
with sync_playwright() as p:
    browser = p.chromium.launch(headless=True)
    page = browser.new_page()
    page.goto('https://example.com', wait_until='networkidle')
    content = page.inner_text('body')
    print(content[:3000])
    browser.close()
" """)
```

### Login then scrape
```python
exec(command="""python3 << 'EOF'
from playwright.sync_api import sync_playwright
with sync_playwright() as p:
    browser = p.chromium.launch(headless=True)
    page = browser.new_page()
    # Login
    page.goto('https://example.com/login')
    page.fill('#username', 'myuser')
    page.fill('#password', 'mypassword')
    page.click('button[type=submit]')
    page.wait_for_url('**/dashboard**')
    # Now scrape protected page
    page.goto('https://example.com/data')
    page.wait_for_load_state('networkidle')
    print(page.inner_text('main'))
    browser.close()
EOF
""")
```

### Extract structured data (tables, lists)
```python
exec(command="""python3 << 'EOF'
from playwright.sync_api import sync_playwright
import json
with sync_playwright() as p:
    browser = p.chromium.launch(headless=True)
    page = browser.new_page()
    page.goto('https://example.com/table-page', wait_until='networkidle')
    # Extract table rows
    rows = page.query_selector_all('table tbody tr')
    data = []
    for row in rows:
        cells = [td.inner_text().strip() for td in row.query_selector_all('td')]
        if cells:
            data.append(cells)
    print(json.dumps(data[:20], ensure_ascii=False, indent=2))
    browser.close()
EOF
""")
```

### Take a screenshot
```python
exec(command="""python3 -c "
from playwright.sync_api import sync_playwright
with sync_playwright() as p:
    browser = p.chromium.launch(headless=True)
    page = browser.new_page(viewport={'width': 1280, 'height': 900})
    page.goto('https://example.com', wait_until='networkidle')
    page.screenshot(path='screenshot.png', full_page=True)
    browser.close()
    print('screenshot saved')
" """)
```

### Handle infinite scroll / pagination
```python
exec(command="""python3 << 'EOF'
from playwright.sync_api import sync_playwright
import time
with sync_playwright() as p:
    browser = p.chromium.launch(headless=True)
    page = browser.new_page()
    page.goto('https://example.com/feed', wait_until='networkidle')
    items = set()
    for _ in range(5):  # scroll 5 times
        new_items = page.query_selector_all('.item-class')
        for item in new_items:
            items.add(item.inner_text().strip())
        # scroll to bottom
        page.evaluate('window.scrollTo(0, document.body.scrollHeight)')
        time.sleep(1.5)
    print(f'Collected {len(items)} unique items')
    for item in list(items)[:20]:
        print(item)
    browser.close()
EOF
""")
```

### Fill and submit a form
```python
exec(command="""python3 << 'EOF'
from playwright.sync_api import sync_playwright
with sync_playwright() as p:
    browser = p.chromium.launch(headless=False)  # headless=False to see what's happening
    page = browser.new_page()
    page.goto('https://example.com/form')
    page.fill('input[name=name]', 'John Doe')
    page.fill('input[name=email]', 'john@example.com')
    page.select_option('select[name=country]', 'CN')
    page.check('input[type=checkbox]#terms')
    page.click('button[type=submit]')
    page.wait_for_load_state('networkidle')
    print('Result:', page.url)
    print(page.inner_text('body')[:500])
    browser.close()
EOF
""")
```

### Intercept network requests (capture API responses)
```python
exec(command="""python3 << 'EOF'
from playwright.sync_api import sync_playwright
import json
captured = []
def handle_response(response):
    if 'api' in response.url and response.status == 200:
        try:
            captured.append({'url': response.url, 'body': response.json()})
        except:
            pass
with sync_playwright() as p:
    browser = p.chromium.launch(headless=True)
    page = browser.new_page()
    page.on('response', handle_response)
    page.goto('https://example.com', wait_until='networkidle')
    print(json.dumps(captured[:3], ensure_ascii=False, indent=2))
    browser.close()
EOF
""")
```

---

## Selector Tips

| Target | Selector |
|--------|----------|
| By ID | `#my-id` |
| By class | `.my-class` |
| By text content | `text=Submit` |
| By placeholder | `[placeholder="Search..."]` |
| Input by name | `input[name=username]` |
| Button by text | `button:has-text("Login")` |
| nth element | `.item >> nth=2` |

## Wait Strategies

```python
page.wait_for_load_state('networkidle')      # wait until no network requests
page.wait_for_selector('.result-list')       # wait for element to appear
page.wait_for_timeout(2000)                  # wait 2 seconds
page.wait_for_url('**/success**')            # wait for URL change
```

## Tips
- Start with `headless=True`; use `headless=False` only for debugging
- `wait_until='networkidle'` is more reliable than `'load'` for SPAs
- If selectors fail, use `page.content()` to inspect the HTML first
- For login flows, add `page.wait_for_url()` after form submit to confirm success
- Save cookies/session: `browser.new_context(storage_state="state.json")`
- User-Agent spoofing: `browser.new_context(user_agent="Mozilla/5.0 ...")`