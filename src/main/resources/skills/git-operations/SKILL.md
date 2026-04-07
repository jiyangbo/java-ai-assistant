---
name: git-operations
description: "Perform Git operations: commit, branch, diff, log, merge, stash, reset. Use when: user asks about git status, wants to commit/push/pull, create branches, view history, resolve conflicts, or manage a git repository. NOT for: non-git file operations."
---

# Git Operations Skill

## When to Use

USE this skill when:
- Checking repository status or history
- Committing, pushing, pulling changes
- Creating/merging/switching branches
- Viewing diffs or blame
- Resolving merge conflicts
- Stashing or reverting changes

## Quick Patterns

### Status & overview
```
git_run(args="status")
git_run(args="log --oneline -20")
git_run(args="log --oneline --graph --all -20")
git_run(args="diff --stat")
```

### Staging & committing
```
git_run(args="add -A")
git_run(args="add src/main/java/com/example/MyFile.java")
git_run(args="commit -m 'feat: add user authentication'")
git_run(args="diff --cached")   # review staged changes before commit
```

### Branch management
```
git_run(args="branch -a")
git_run(args="checkout -b feature/my-feature")
git_run(args="checkout main")
git_run(args="merge feature/my-feature")
git_run(args="branch -d feature/done")
```

### Remote operations
```
git_run(args="remote -v")
git_run(args="fetch origin")
git_run(args="pull origin main")
git_run(args="push origin feature/my-feature")
```

### View changes
```
git_run(args="diff HEAD~1 HEAD")               # last commit changes
git_run(args="show HEAD")                       # full last commit
git_run(args="log --follow -p src/Main.java")   # file history
git_run(args="blame src/Main.java")             # line-by-line authors
```

### Stash
```
git_run(args="stash")
git_run(args="stash list")
git_run(args="stash pop")
git_run(args="stash drop stash@{0}")
```

### Undo / reset
```
git_run(args="checkout -- src/Main.java")   # discard unstaged changes in file
git_run(args="reset HEAD src/Main.java")    # unstage a file
git_run(args="revert HEAD")                 # safe undo last commit (creates new commit)
```

### Search history
```
git_run(args="log --all --grep='bug fix' --oneline")
git_run(args="log -S 'function_name' --oneline")   # find when code was added/removed
```

## Tips
- Always run `git_run(args="status")` first to understand current state
- Prefer `revert` over `reset --hard` for undoing published commits
- Before merging, check `git_run(args="diff main...feature-branch --stat")` to preview
- Use `git_run(args="log --oneline -10")` to quickly review recent history
- For merge conflicts: read the conflicting files with `read_file`, resolve manually, then `git add` and `commit`