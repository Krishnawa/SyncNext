# SyncNest server monitor.
#
# The app sends this exact file to `python3 -` over its authenticated SSH connection. It only reads
# from /proc and /sys and runs a few fixed, read-only commands. It takes no input from the app,
# writes nothing, needs no root and installs nothing. Anything it cannot read is reported as null,
# never as zero. (An optional argument names a fake filesystem root, used only by the tests.)
import json, os, platform, re, shutil, subprocess, sys, time

ROOT = sys.argv[1].rstrip("/") if len(sys.argv) > 1 else ""


def read(path):
    try:
        with open(ROOT + path, "r", errors="replace") as f:
            return f.read().strip()
    except (OSError, ValueError):
        return None


def number(path, scale=1.0):
    text = read(path)
    try:
        return int(text) / scale
    except (TypeError, ValueError):
        return None


def listdir(path):
    try:
        return sorted(os.listdir(ROOT + path), key=natural)
    except OSError:
        return []


def natural(name):
    return [int(p) if p.isdigit() else p for p in re.split(r"(\d+)", name)]


def run(*command):
    # Commands are only run against the real system, never for the fake test root.
    if ROOT or not shutil.which(command[0]):
        return None
    try:
        done = subprocess.run(command, capture_output=True, text=True, timeout=4, stdin=subprocess.DEVNULL)
    except (OSError, subprocess.SubprocessError):
        return None
    return done.stdout


def cpu():
    times, total = [], None
    for line in (read("/proc/stat") or "").splitlines():
        parts = line.split()
        if not parts or not parts[0].startswith("cpu"):
            continue
        values = [int(v) for v in parts[1:9]]
        idle = values[3] + (values[4] if len(values) > 4 else 0)
        entry = {"busy": sum(values) - idle, "total": sum(values)}
        if parts[0] == "cpu":
            total = entry
        else:
            times.append(entry)
    model, cores, physical, mhz = None, set(), None, []
    for line in (read("/proc/cpuinfo") or "").splitlines():
        key, _, value = line.partition(":")
        key, value = key.strip(), value.strip()
        if key == "model name" and not model:
            model = value
        elif key == "physical id":
            physical = value
        elif key == "core id":
            cores.add((physical, value))
        elif key == "cpu MHz":
            try:
                mhz.append(float(value))
            except ValueError:
                pass
    current = [number("/sys/devices/system/cpu/%s/cpufreq/scaling_cur_freq" % d, 1000)
               for d in listdir("/sys/devices/system/cpu") if re.fullmatch(r"cpu\d+", d)]
    current = [c for c in current if c is not None] or mhz
    load = (read("/proc/loadavg") or "").split()
    return {
        "model": model,
        "cores": len(cores) or None,
        "threads": len(times) or None,
        "mhz": sum(current) / len(current) if current else None,
        "total": total,
        "perCore": times,
        "load": [float(v) for v in load[:3]] if len(load) >= 3 else None,
    }


def temperatures():
    sensors = []
    for hw in listdir("/sys/class/hwmon"):
        base = "/sys/class/hwmon/" + hw
        chip = read(base + "/name") or hw
        for entry in listdir(base):
            match = re.fullmatch(r"temp(\d+)_input", entry)
            if not match:
                continue
            value = number(base + "/" + entry, 1000)
            # -40..150 C: anything else is a disconnected or broken sensor, not a temperature.
            if value is None or not -40 < value < 150:
                continue
            index = match.group(1)
            label = read(base + "/temp%s_label" % index) or "temp%s" % index
            sensors.append({"chip": chip, "label": label, "celsius": value,
                            "max": number(base + "/temp%s_crit" % index, 1000)})
    if not sensors:
        for zone in listdir("/sys/class/thermal"):
            if not zone.startswith("thermal_zone"):
                continue
            value = number("/sys/class/thermal/%s/temp" % zone, 1000)
            if value is not None and -40 < value < 150:
                sensors.append({"chip": "thermal", "label": read("/sys/class/thermal/%s/type" % zone) or zone,
                                "celsius": value, "max": None})
    return sensors


def memory():
    info = {}
    for line in (read("/proc/meminfo") or "").splitlines():
        parts = line.split()
        if len(parts) >= 2:
            info[parts[0].rstrip(":")] = int(parts[1]) * 1024
    return {key: info.get(name) for key, name in (
        ("total", "MemTotal"), ("free", "MemFree"), ("available", "MemAvailable"),
        ("swapTotal", "SwapTotal"), ("swapFree", "SwapFree"))}


def disk_of(device):
    """Kernel name of the block device behind a mount, e.g. nvme0n1p2 or dm-0."""
    if not device.startswith("/dev/"):
        return None
    path = os.path.realpath(ROOT + device) if not ROOT else device
    return os.path.basename(path)


def parent_disk(name):
    if re.fullmatch(r"(nvme\d+n\d+|mmcblk\d+)p\d+", name):
        return name.rsplit("p", 1)[0]
    if re.fullmatch(r"(sd|vd|hd|xvd)[a-z]+\d+", name):
        return name.rstrip("0123456789")
    slaves = listdir("/sys/class/block/%s/slaves" % name)
    return parent_disk(slaves[0]) if slaves else name


def disks():
    io = {}
    for line in (read("/proc/diskstats") or "").splitlines():
        p = line.split()
        if len(p) >= 13:
            io[p[2]] = {"readBytes": int(p[5]) * 512, "writeBytes": int(p[9]) * 512, "busyMs": int(p[12])}
    mounts, seen = [], set()
    for line in (read("/proc/mounts") or "").splitlines():
        p = line.split()
        if len(p) < 3:
            continue
        device, point, kind = p[0], p[1].replace("\\040", " "), p[2]
        network = kind in ("nfs", "nfs4", "cifs", "smb3", "fuseblk", "zfs")
        if not (device.startswith("/dev/") or network) or kind in ("squashfs", "iso9660"):
            continue
        if device in seen or point.startswith(("/snap/", "/var/lib/docker/")):
            continue
        seen.add(device)
        try:
            if ROOT:
                total, free, available = 1000 * 4096, 400 * 4096, 350 * 4096
            else:
                s = os.statvfs(point)
                total, free, available = s.f_blocks * s.f_frsize, s.f_bfree * s.f_frsize, s.f_bavail * s.f_frsize
        except OSError:
            continue
        if total <= 0:
            continue
        name = disk_of(device)
        media = None
        if name:
            disk = parent_disk(name)
            rotational = read("/sys/block/%s/queue/rotational" % disk)
            if disk.startswith("nvme"):
                media = "NVMe SSD"
            elif rotational == "1":
                media = "Hard disk"
            elif rotational == "0":
                media = "SSD / flash"
        mounts.append({"mount": point, "device": device, "fs": kind, "media": media,
                       "total": total, "used": total - free, "available": available, "io": io.get(name)})
    nvme = []
    for controller in listdir("/sys/class/nvme"):
        base = "/sys/class/nvme/" + controller
        nvme.append({"name": controller, "model": read(base + "/model"), "state": read(base + "/state")})
    return mounts, nvme


def network():
    addresses, route = {}, None
    text = run("ip", "-j", "-4", "addr", "show")
    try:
        for item in json.loads(text or "[]"):
            addresses[item.get("ifname")] = [a.get("local") for a in item.get("addr_info", []) if a.get("local")]
        defaults = json.loads(run("ip", "-j", "-4", "route", "show", "default") or "[]")
        route = min(defaults, key=lambda r: r.get("metric", 0)).get("dev") if defaults else None
    except (ValueError, AttributeError, TypeError):
        pass
    if route is None:
        for line in (read("/proc/net/route") or "").splitlines()[1:]:
            p = line.split()
            if len(p) > 1 and p[1] == "00000000":
                route = p[0]
                break
    interfaces = []
    for line in (read("/proc/net/dev") or "").splitlines()[2:]:
        name, _, rest = line.partition(":")
        name, p = name.strip(), rest.split()
        if name == "lo" or name.startswith(("veth", "br-", "docker", "virbr")) or len(p) < 16:
            continue
        state = read("/sys/class/net/%s/operstate" % name)
        interfaces.append({"name": name, "rx": int(p[0]), "tx": int(p[8]), "state": state,
                           "ipv4": addresses.get(name, []), "default": name == route})
    return interfaces


def power():
    batteries, adapters = [], []
    for name in listdir("/sys/class/power_supply"):
        base = "/sys/class/power_supply/" + name
        kind = read(base + "/type")
        if kind == "Mains":
            online = read(base + "/online")
            adapters.append({"name": name, "online": None if online is None else online == "1"})
        # scope=Device is the battery of a mouse or similar, not the laptop's.
        if kind != "Battery" or read(base + "/scope") == "Device" or read(base + "/present") == "0":
            continue
        volts = number(base + "/voltage_now", 1e6)
        amps = number(base + "/current_now", 1e6)
        watts = number(base + "/power_now", 1e6)
        design_volts = number(base + "/voltage_min_design", 1e6)
        watt_source = "measured" if watts is not None else None
        if watts is None and volts is not None and amps is not None:
            watts, watt_source = abs(amps) * volts, "calculated"
        full = number(base + "/energy_full", 1e6)
        design = number(base + "/energy_full_design", 1e6)
        now = number(base + "/energy_now", 1e6)
        unit = "Wh"
        if full is None:
            full = number(base + "/charge_full", 1e6)
            design = number(base + "/charge_full_design", 1e6)
            now = number(base + "/charge_now", 1e6)
            unit = "Ah"
        status = read(base + "/status")
        # Remaining time is an estimate, and only offered when the draw is large enough to mean something.
        rate = None
        if unit == "Wh" and watts is not None and abs(watts) > 0.5:
            rate = abs(watts)
        elif unit == "Ah" and amps is not None and abs(amps) > 0.05:
            rate = abs(amps)
        remaining = None
        if rate and now is not None:
            if status == "Discharging":
                remaining = now / rate * 3600
            elif status == "Charging" and full is not None and full > now:
                remaining = (full - now) / rate * 3600
        health = None
        if full and design and design > 0:
            health = min(100.0, full / design * 100)
        batteries.append({
            "name": name, "model": read(base + "/model_name"), "percent": number(base + "/capacity"),
            "status": status, "volts": volts, "amps": None if amps is None else abs(amps),
            "watts": None if watts is None else abs(watts), "wattsSource": watt_source,
            "health": health, "full": full, "design": design, "unit": unit,
            "cycles": number(base + "/cycle_count") or None, "designVolts": design_volts,
            "secondsRemaining": remaining,
        })
    return batteries, adapters


UNITS = (("SSH", ("ssh.service", "ssh.socket"), "sshd"), ("Jellyfin", ("jellyfin.service",), "jellyfin"),
         ("Samba", ("smbd.service",), "smbd"), ("Tailscale", ("tailscaled.service",), "tailscaled"))


def services():
    states = {}
    text = run("systemctl", "show", "--property=Id,LoadState,ActiveState", "--no-pager",
               *[u for _, units, _ in UNITS for u in units])
    # Empty output means systemd could not be asked, which is not the same as "not installed".
    text = text if text and text.strip() else None
    for block in (text or "").split("\n\n"):
        item = dict(line.split("=", 1) for line in block.splitlines() if "=" in line)
        if "Id" in item:
            states[item["Id"]] = item
    processes = set()
    for pid in listdir("/proc"):
        if pid.isdigit():
            processes.add(read("/proc/%s/comm" % pid))
    result = []
    for label, units, process in UNITS:
        found = [states[u] for u in units if states.get(u, {}).get("LoadState") == "loaded"]
        if any(u.get("ActiveState") in ("active", "reloading") for u in found):
            state = "running"
        elif process in processes:
            state = "running"  # for example Jellyfin in a container
        elif found:
            state = "failed" if any(u.get("ActiveState") == "failed" for u in found) else "stopped"
        elif text is None:
            state = "unknown"
        else:
            state = "not installed"
        result.append({"name": label, "state": state})
    return result


def tailscale():
    text = run("tailscale", "status", "--json", "--peers=false")
    try:
        data = json.loads(text) if text else None
        if not data:
            return None
        me = data.get("Self") or {}
        return {"state": data.get("BackendState"), "online": me.get("Online"),
                "addresses": me.get("TailscaleIPs") or []}
    except (ValueError, AttributeError):
        return None


def system():
    release = {}
    for line in (read("/etc/os-release") or "").splitlines():
        key, _, value = line.partition("=")
        release[key] = value.strip('"')
    uptime = (read("/proc/uptime") or "").split()
    boot = None
    for line in (read("/proc/stat") or "").splitlines():
        if line.startswith("btime "):
            boot = int(line.split()[1])
    return {
        "os": release.get("PRETTY_NAME"),
        "kernel": read("/proc/sys/kernel/osrelease") or (None if ROOT else platform.release()),
        "hostname": read("/proc/sys/kernel/hostname") or (None if ROOT else platform.node()),
        "arch": platform.machine() or None,
        "uptime": float(uptime[0]) if uptime else None,
        "bootTime": boot,
    }


def section(function, fallback):
    # One unreadable or unexpected file must not take the whole report down.
    try:
        return function()
    except Exception as error:  # noqa: BLE001
        errors.append("%s: %s" % (function.__name__, type(error).__name__))
        return fallback


errors = []
started = time.monotonic()
mounts, nvme = section(disks, ([], []))
batteries, adapters = section(power, ([], []))
print(json.dumps({
    "version": 1,
    "time": time.time(),
    "monotonic": time.monotonic(),
    "system": section(system, {}),
    "cpu": section(cpu, {}),
    "temperatures": section(temperatures, []),
    "memory": section(memory, {}),
    "mounts": mounts,
    "nvme": nvme,
    "network": section(network, []),
    "batteries": batteries,
    "adapters": adapters,
    "services": section(services, []),
    "tailscale": section(tailscale, None),
    "errors": errors,
}))
