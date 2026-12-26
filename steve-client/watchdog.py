"""
Zero-token 24/7 local watchdog and compact telemetry summarizer for Steve Live.

- Keeps `steve-client/live.py` running continuously on local hardware (auto-restarts on crashes).
- Pause/rebuild friendly: touch `steve-client/build/record/client/stop.live` to stop Minecraft
  for a mod rebuild; remove `stop.live` (or run `offline.py`) and watchdog automatically relaunches.
- Touch `steve-client/build/record/client/stop.watchdog` to exit the watchdog completely.
- Writes a compact ~25-line summary every 30s to `steve-client/build/record/client/steve-digest.txt`
  so scheduled AI engineering check-ins consume minimal tokens.
"""
from __future__ import annotations

import collections
import datetime
import json
import re
import subprocess
import sys
import time
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parent
CLIENT_DIR = ROOT / "build" / "record" / "client"
CONSOLE_LOG = CLIENT_DIR / "live-console.txt"
DIGEST_FILE = CLIENT_DIR / "steve-digest.txt"
STOP_LIVE = CLIENT_DIR / "stop.live"
STOP_WATCHDOG = CLIENT_DIR / "stop.watchdog"
JOURNAL_URL = "http://127.0.0.1:18485/journal.json"

ACTION_RE = re.compile(r"Steve \S+ action=(\S+)(?: goal=\[(.*?)\])? ms=(\d+)")
CRAFT_RE = re.compile(r"OUTING crafted (.+)")


def fetch_journal() -> dict | None:
    try:
        with urllib.request.urlopen(JOURNAL_URL, timeout=3) as resp:
            return json.loads(resp.read().decode("utf-8", errors="replace"))
    except Exception:
        return None


def tail_lines(path: Path, max_lines: int = 400) -> list[str]:
    if not path.is_file():
        return []
    try:
        data = path.read_text(encoding="utf-8", errors="replace").splitlines()
        return data[-max_lines:]
    except Exception:
        return []


def write_digest(start_ts: float, restarts: int, live_running: bool) -> None:
    CLIENT_DIR.mkdir(parents=True, exist_ok=True)
    now = datetime.datetime.now().strftime("%Y-%m-%d %H:%M:%S")
    uptime_min = int((time.time() - start_ts) // 60)
    j = fetch_journal()
    lines = tail_lines(CONSOLE_LOG, 400)

    action_counts: collections.Counter[str] = collections.Counter()
    ms_samples: list[int] = []
    crafted: list[str] = []
    loop_alerts = 0
    errors: list[str] = []

    for line in lines:
        m = ACTION_RE.search(line)
        if m:
            act = m.group(1)
            action_counts[act.split(":")[0]] += 1
            ms_samples.append(int(m.group(3)))
        mc = CRAFT_RE.search(line)
        if mc:
            crafted.append(mc.group(1).strip())
        if "Loop detected" in line:
            loop_alerts += 1
        if "model request failed" in line or "Exception" in line:
            errors.append(line.strip()[-110:])

    avg_ms = int(sum(ms_samples) / len(ms_samples)) if ms_samples else 0
    out: list[str] = [
        f"# Steve Live Digest ({now})",
        f"Status: {'LIVE' if live_running else 'PAUSED/STARTING'} | Uptime: {uptime_min}m | Restarts: {restarts} | ModelAvg: {avg_ms}ms | RecentLoopAlerts: {loop_alerts}",
    ]

    if j:
        inv = j.get("inventory") or {}
        inv_str = ", ".join(f"{k}:{v}" for k, v in list(inv.items())[:14]) or "(empty)"
        out.append(
            f"State: Day {j.get('day','?')} | Pos ({j.get('position','?')}) | HP {j.get('health','?')} | Food {j.get('food','?')} | "
            f"Armor {j.get('armor',0)} | Shield {j.get('shield',False)} | K/D {j.get('kills',0)}/{j.get('deaths',0)} | Model {j.get('model','?')}"
        )
        out.append(f"Goal: {j.get('want','')} | Project: {j.get('project','')} | Activity: {j.get('activity','')}")
        out.append(f"Inventory: {inv_str}")
        entries = j.get("entries") or []
        out.append("Recent Journal (newest 8):")
        for e in entries[:8]:
            out.append(f"  - [{e.get('time','')}] {e.get('kind','')}: {e.get('text','')}")
    else:
        out.append("State: (viewer endpoint not responding yet)")

    if action_counts:
        top_acts = ", ".join(f"{k}={v}" for k, v in action_counts.most_common(10))
        out.append(f"Recent Actions (last 400 log lines): {top_acts}")
    if crafted:
        out.append(f"Recently Crafted: {', '.join(crafted[-8:])}")
    if errors:
        out.append("Recent Errors (last 3):")
        for err in errors[-3:]:
            out.append(f"  ! {err}")

    DIGEST_FILE.write_text("\n".join(out) + "\n", encoding="utf-8")


def main() -> int:
    start_ts = time.time()
    restarts = 0
    proc: subprocess.Popen | None = None
    last_digest = 0.0

    print(f"[watchdog] Starting Steve 24/7 watchdog (digest -> {DIGEST_FILE})", flush=True)
    while not STOP_WATCHDOG.exists():
        if STOP_LIVE.exists():
            if proc is not None and proc.poll() is None:
                try:
                    proc.wait(timeout=12)
                except subprocess.TimeoutExpired:
                    proc.terminate()
            proc = None
        else:
            if proc is None or proc.poll() is not None:
                if proc is not None:
                    restarts += 1
                    print(f"[watchdog] live.py exited ({proc.returncode}); restarting (#{restarts})...", flush=True)
                    time.sleep(3)
                proc = subprocess.Popen([sys.executable, "-u", str(ROOT / "live.py")], cwd=str(ROOT.parent))
                print(f"[watchdog] Launched live.py (pid={proc.pid})", flush=True)

        now = time.time()
        if now - last_digest >= 30.0:
            write_digest(start_ts, restarts, proc is not None and proc.poll() is None)
            last_digest = now
        time.sleep(2.0)

    print("[watchdog] stop.watchdog detected; stopping live.py cleanly...", flush=True)
    STOP_LIVE.write_text("stop", encoding="utf-8")
    if proc is not None and proc.poll() is None:
        try:
            proc.wait(timeout=15)
        except subprocess.TimeoutExpired:
            proc.terminate()
    STOP_WATCHDOG.unlink(missing_ok=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
