---
name: code-analysis
description: "Read, understand, review, and refactor code. Use when: user asks to explain/review/refactor/fix/optimize code, understand a codebase, find bugs, or add features to existing code. NOT for: running code (use shell skill), web scraping, data analysis."
---

# Code Analysis & Refactoring Skill

## When to Use

USE this skill when:
- Reading and explaining existing code
- Finding bugs or code smells
- Refactoring or optimizing code
- Adding new features to existing codebase
- Writing tests for existing code

## Workflow

### 1. Understand the codebase first
```
read_file(path="src/main/java/com/example/Service.java")
```
For directory structure:
```bash
exec(command="find src -name '*.java' | head -50")
exec(command="find . -name '*.py' -not -path '*/.*' | head -50")
```

### 2. Search for relevant code
```bash
# Find all usages of a class/function
exec(command="grep -rn 'ClassName' src/ --include='*.java'")
exec(command="grep -rn 'function_name' . --include='*.py'")

# Find TODO/FIXME comments
exec(command="grep -rn 'TODO\\|FIXME\\|HACK' src/")
```

### 3. Run linters / static analysis
```bash
# Python
exec(command="cd workspace && pip install flake8 -q && flake8 script.py")
exec(command="cd workspace && python -m py_compile script.py && echo OK")

# Java (check for compilation errors)
exec(command="javac -cp . src/Main.java 2>&1")

# JavaScript
exec(command="node --check script.js")
```

### 4. Run tests
```bash
exec(command="cd project && python -m pytest tests/ -v 2>&1 | tail -30")
exec(command="cd project && npm test 2>&1 | tail -30")
exec(command="cd project && mvn test -q 2>&1 | tail -30")
```

### 5. Write refactored code
After reading and understanding:
```
write_file(path="src/refactored.py", content="...")
```

## Tips
- Always read the file before modifying it
- For large codebases, start with `find` to get the structure, then read key files
- When adding features, read related files first to understand patterns and conventions
- Check imports/dependencies before suggesting new code
- Prefer showing diffs (old vs new) when explaining changes