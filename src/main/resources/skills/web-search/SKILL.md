---
name: web-search
description: "Search and extract information from web pages. Use when: user asks to find, look up, research, or get info from the internet. NOT for: local file operations, database queries, or when user explicitly wants shell commands."
---

# Web Search & Fetch Skill

## When to Use

✅ USE this skill when:
- User provides a URL and wants its content
- User wants to scrape/extract data from a website
- User asks to "check", "look up", or "get info from" a website

❌ DON'T use this skill when:
- Task requires login/authentication (use `exec` with a headless browser)
- Page is JavaScript-rendered SPA (use `exec` with playwright/puppeteer)
- Task needs multiple pages with pagination (write a script with `exec`)

## Quick Start

### Single page fetch
Use `fetch_page` tool directly:
```
fetch_page(url="https://example.com", selector="table")
```

### Extract specific data
Use CSS selector to target elements:
- `table` — extract all tables
- `.product-list` — target by class
- `#main-content` — target by ID
- `article` — semantic article tag

### Multi-page scraping
When you need multiple pages, use `exec` to write a Python script:
```python
import requests
from bs4 import BeautifulSoup

results = []
for page in range(1, 6):
    r = requests.get(f"https://example.com/list?page={page}",
                     headers={"User-Agent": "Mozilla/5.0"})
    soup = BeautifulSoup(r.text, "html.parser")
    for item in soup.select(".item"):
        results.append({
            "name": item.select_one(".name").text.strip(),
            "price": item.select_one(".price").text.strip()
        })

import json
print(json.dumps(results, ensure_ascii=False, indent=2))
```

## Tips
- Always check if `fetch_page` works first before writing scripts
- For tables, `selector="table"` returns all tables as Markdown
- If the page returns 403, try adding a realistic User-Agent in exec/requests
- Save large results with `write_file` to avoid losing data
