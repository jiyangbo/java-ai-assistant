---
name: system-diagnostics
description: "Monitor system resources, inspect processes, check network, diagnose performance issues. Use when: user asks about CPU/memory/disk usage, running processes, network ports, system info, environment variables, or wants to diagnose performance problems."
---

# System Diagnostics Skill

## When to Use

USE this skill when:
- Checking CPU, memory, disk usage
- Listing or killing processes
- Inspecting network connections and ports
- Getting system/OS/hardware info
- Diagnosing performance bottlenecks
- Checking environment variables

## Quick Patterns

### System overview
```bash
exec(command="uname -a")                         # OS info
exec(command="hostname && whoami")               # host and user
exec(command="uptime")                           # system uptime and load
```

### CPU & Memory
```bash
# Windows
exec(command="wmic cpu get Name,NumberOfCores,MaxClockSpeed /format:list")
exec(command="wmic OS get TotalVisibleMemorySize,FreePhysicalMemory /format:list")
exec(command="tasklist /fo csv | sort /r | head -20")   # top processes

# Linux/Mac
exec(command="top -bn1 | head -20")
exec(command="free -h")
exec(command="ps aux --sort=-%mem | head -15")
exec(command="vmstat 1 5")
```

### Disk usage
```bash
# Windows
exec(command="wmic logicaldisk get DeviceID,Size,FreeSpace /format:list")

# Linux/Mac
exec(command="df -h")
exec(command="du -sh /var/log/* | sort -rh | head -10")
exec(command="lsblk")
```

### Network
```bash
# Active connections
exec(command="netstat -ano | findstr LISTENING")   # Windows
exec(command="ss -tlnp")                           # Linux
exec(command="lsof -i -P -n | grep LISTEN")       # Mac

# Network interfaces
exec(command="ipconfig /all")    # Windows
exec(command="ip addr show")     # Linux
exec(command="ifconfig")         # Mac/Linux

# Check if port is open
exec(command="netstat -ano | findstr :8080")       # Windows
exec(command="ss -tlnp | grep 8080")               # Linux
```

### Processes
```bash
# Windows
exec(command="tasklist /fo csv")
exec(command="taskkill /PID 1234 /F")

# Linux/Mac
exec(command="pgrep -fl java")
exec(command="kill -9 1234")
exec(command="lsof -p 1234")     # files opened by process
```

### Java / JVM specific
```bash
exec(command="java -version")
exec(command="javac -version")
exec(command="jps -lv")                             # list Java processes
exec(command="jstat -gc 1234 1000 5")              # GC stats (PID, interval, count)
exec(command="jstack 1234 2>&1 | head -50")        # thread dump
```

### Environment
```bash
exec(command="env | sort")            # all env vars (Linux/Mac)
exec(command="set")                   # Windows
exec(command="echo $PATH")            # PATH variable
exec(command="echo %JAVA_HOME%")      # Windows env var
```

### Log inspection
```bash
exec(command="tail -f /var/log/syslog")
exec(command="journalctl -u myservice -n 50")
exec(command="tail -200 app.log | grep -i error")
```

## Tips
- On Windows use `wmic` and `tasklist` for process/system info
- On Linux/Mac use `ps`, `top`, `free`, `df`
- For Java apps: `jps` to find PID, then `jstack`/`jstat` to diagnose
- Port conflicts: find process using port, then decide to kill or reconfigure
- Always check available memory before running memory-intensive operations