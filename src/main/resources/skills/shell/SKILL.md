---
name: shell
description: "Execute shell commands, scripts, and CLI tools. Use when: running database queries (psql/mysql/sqlite3), installing packages, processing files with CLI tools, running Python/Node scripts, or any task requiring system-level access. NOT for: simple web fetching (use fetch_page), pure text questions."
---

# Shell Execution Skill

## When to Use

✅ USE this skill when:
- Querying databases: `psql`, `mysql`, `sqlite3`, MongoDB CLI
- Running scripts: Python, Node.js, bash
- Installing packages: `pip install`, `npm install`
- File processing: `jq`, `csvkit`, `awk`, `grep`
- Any task needing persistent files in workspace

## Database Queries

### PostgreSQL
```bash
psql "postgresql://user:pass@host:5432/dbname" -c "SELECT count(*) FROM users;"

# Export to CSV
psql "postgresql://user:pass@host/db" -c "\COPY (SELECT * FROM orders) TO '/tmp/orders.csv' CSV HEADER"
```

### MySQL
```bash
mysql -h host -u user -pPASSWORD dbname -e "SELECT * FROM products LIMIT 10;"
```

### SQLite
```bash
sqlite3 /path/to/database.db "SELECT * FROM table LIMIT 5;"
sqlite3 database.db ".headers on" ".mode csv" "SELECT * FROM users;" > output.csv
```

### MongoDB
```bash
mongosh "mongodb://localhost:27017/mydb" --eval "db.users.countDocuments()"
```

## Python Scripts

When logic is complex, write a script with `exec` + `write_file`:

```bash
# Step 1: write the script
write_file(path="query.py", content="""
import psycopg2, json
conn = psycopg2.connect("postgresql://...")
cur = conn.cursor()
cur.execute("SELECT id, name, email FROM users WHERE created_at > NOW() - INTERVAL '7 days'")
rows = [{"id": r[0], "name": r[1], "email": r[2]} for r in cur.fetchall()]
print(json.dumps(rows, ensure_ascii=False))
""")

# Step 2: run it
exec(command="python3 query.py")
```

## Tips
- Always `exec(command="which psql")` first to check if a tool exists
- For long-running tasks, save intermediate results with `write_file`
- Use `exec(command="pip install requests -q")` to install missing packages
- Workspace directory persists between calls in the same session
