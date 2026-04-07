---
name: data-processing
description: "Analyze, transform, and visualize structured data (CSV, JSON, Excel). Use when: user wants to analyze data, calculate statistics, filter/sort/group data, convert file formats, or generate reports from data files. NOT for: database queries (use shell skill), web scraping."
---

# Data Processing Skill

## When to Use

USE this skill when:
- Analyzing CSV / JSON / Excel files
- Calculating statistics, aggregations, summaries
- Filtering, sorting, grouping data
- Converting between data formats
- Generating data reports

## Quick Patterns

### Read and summarize a CSV
```python
exec(command="""python3 -c "
import pandas as pd
df = pd.read_csv('data.csv')
print(df.shape)
print(df.dtypes)
print(df.describe())
print(df.head())
" """)
```

### Filter and aggregate
```python
exec(command="""python3 -c "
import pandas as pd
df = pd.read_csv('sales.csv')
# Filter
recent = df[df['date'] > '2024-01-01']
# Group by
summary = recent.groupby('category')['amount'].agg(['sum','mean','count'])
print(summary.to_markdown())
" """)
```

### JSON analysis
```python
exec(command="""python3 -c "
import json
with open('data.json') as f:
    data = json.load(f)
# Explore structure
if isinstance(data, list):
    print(f'Array of {len(data)} items')
    print('First item keys:', list(data[0].keys()) if data else 'empty')
elif isinstance(data, dict):
    print('Keys:', list(data.keys()))
" """)
```

### Convert CSV to JSON
```python
exec(command="""python3 -c "
import pandas as pd, json
df = pd.read_csv('input.csv')
result = df.to_dict(orient='records')
print(json.dumps(result[:3], ensure_ascii=False, indent=2))
" """)
```

### Excel file
```python
exec(command="pip install openpyxl -q")
exec(command="""python3 -c "
import pandas as pd
xls = pd.ExcelFile('data.xlsx')
print('Sheets:', xls.sheet_names)
df = pd.read_excel('data.xlsx', sheet_name=0)
print(df.head())
" """)
```

### Find missing values
```python
exec(command="""python3 -c "
import pandas as pd
df = pd.read_csv('data.csv')
missing = df.isnull().sum()
print(missing[missing > 0])
" """)
```

## Tips
- Always do a quick `shape` + `head()` + `describe()` first to understand the data
- Install pandas if needed: `exec(command="pip install pandas -q")`
- For large files, use `nrows=1000` to preview: `pd.read_csv('file.csv', nrows=1000)`
- Present results as markdown tables using `df.to_markdown()` (needs `pip install tabulate -q`)
- Save transformed data: `df.to_csv('output.csv', index=False)`
