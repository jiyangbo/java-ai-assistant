---
name: http-fetch
description: "Call REST APIs and HTTP endpoints, parse JSON responses. Use when: user wants to call an API, check an endpoint, fetch JSON data from a URL, or interact with REST services. NOT for: HTML web pages (use web-search skill), complex multi-step API flows (write a script)."
---

# HTTP / REST API Skill

## When to Use

✅ USE this skill when:
- Calling REST APIs that return JSON
- Checking API endpoints / health checks
- Fetching structured data from services

## Quick Patterns

### GET JSON API
```bash
curl -s "https://api.example.com/users" \
  -H "Authorization: Bearer TOKEN" \
  -H "Accept: application/json" | python3 -m json.tool
```

### POST with JSON body
```bash
curl -s -X POST "https://api.example.com/query" \
  -H "Content-Type: application/json" \
  -d '{"query": "SELECT * FROM users LIMIT 5"}' | python3 -m json.tool
```

### Parse JSON with jq (if available)
```bash
curl -s "https://api.example.com/products" | jq '.data[] | {id, name, price}'
```

### Parse JSON with Python (always available)
```bash
curl -s "https://api.example.com/data" | python3 -c "
import json, sys
data = json.load(sys.stdin)
for item in data.get('items', []):
    print(f\"{item['id']}: {item['name']}\")
"
```

## Tips
- Use `fetch_page` first for simple cases; switch to `exec` + curl for APIs needing headers
- Save API responses: `curl ... > response.json` then `read_file("response.json")`
- For paginated APIs, write a Python loop with `exec`
