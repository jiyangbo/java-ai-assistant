---
name: file-management
description: "Search, read, write, move, rename, and batch-process files and directories. Use when: user wants to find files, bulk rename, search file content, organize directories, compare files, or do any file system operation. NOT for: database operations, git operations."
---

# File Management Skill

## When to Use

USE this skill when:
- Finding files by name, type, or content
- Reading or writing file contents
- Batch renaming or moving files
- Comparing files or directories
- Organizing folder structures

## Quick Patterns

### Find files
```bash
exec(command="find /path -name '*.log' -newer /tmp/marker")
exec(command="find . -type f -name '*.java' | wc -l")
exec(command="find . -size +10M -type f")                  # files larger than 10MB
exec(command="find . -mtime -7 -type f")                   # modified in last 7 days
```

### Search content in files
```bash
exec(command="grep -rn 'TODO' src/ --include='*.java' -l")          # files containing TODO
exec(command="grep -rn 'error' /var/log/ --include='*.log' -c")     # count matches per file
exec(command="grep -rn 'pattern' . --include='*.py' -A 2 -B 2")    # with context lines
```

### Read files
```
read_file(path="/path/to/file.txt")
```
For large files, use exec with head/tail:
```bash
exec(command="head -50 /path/to/large.log")
exec(command="tail -100 /path/to/app.log")
exec(command="wc -l /path/to/file.txt")
```

### Write / create files
```
write_file(path="output.txt", content="...")
```

### Batch rename
```bash
# Rename all .txt to .md
exec(command="for f in *.txt; do mv \"$f\" \"${f%.txt}.md\"; done")

# Add prefix to files
exec(command="for f in *.jpg; do mv \"$f\" \"2024_$f\"; done")
```

### Copy / move files
```bash
exec(command="cp -r source_dir/ dest_dir/")
exec(command="mv old_name.txt new_name.txt")
exec(command="rsync -av source/ dest/")        # sync with progress
```

### Compare files/dirs
```bash
exec(command="diff file1.txt file2.txt")
exec(command="diff -r dir1/ dir2/ --brief")   # only show differing files
```

### Disk usage
```bash
exec(command="du -sh /path/to/dir")
exec(command="du -sh * | sort -rh | head -20")   # top 20 largest items
exec(command="df -h")                             # disk space overview
```

### Compress / extract
```bash
exec(command="tar -czf archive.tar.gz /path/to/dir")
exec(command="tar -xzf archive.tar.gz -C /target/dir")
exec(command="unzip file.zip -d /target/dir")
exec(command="zip -r archive.zip /path/to/dir")
```

### File permissions (Linux/Mac)
```bash
exec(command="ls -la /path/to/dir")
exec(command="chmod 755 script.sh")
exec(command="chown user:group file.txt")
```

## Tips
- Always use `read_file` to inspect a file before modifying it
- For binary files (images, zip), use `exec` with appropriate CLI tools
- Use absolute paths when possible to avoid working directory confusion
- For destructive operations (delete, overwrite), confirm the path is correct first
- Windows paths: use either `C:/path/to/file` or `C:\\path\\to\\file`