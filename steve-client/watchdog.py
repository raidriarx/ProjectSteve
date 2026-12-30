"""
Zero-token 24/7 local watchdog and compact telemetry summarizer for Live companion runs.

- Keeps `steve-client/live.py` running continuously on local hardware (auto-restarts on crashes).
- Supports default vanilla Steve, isolated named worlds (`--name Alden --world alden --seed ...`),
  and `--modpack` with automatic RAM check + vanilla fallback.
- Pause/rebuild friendly: touch `<client_dir>/stop.live` (or `client/stop.live`) to stop Minecraft
  for a mod rebuild; remove `stop.live` and watchdog automatically relaunches.
- Touch `steve-client/build/record/client/stop.watchdog` to exit the watchdog completely.
- Writes a compact ~25-line summary every 30s to `steve-client/build/record/client/steve-digest.txt`.
"""
from __future__ import annotations

import argparse
import collections
import datetime
import json
import os
import re
import subprocess
import sys
import time
import urllib.request
from pathlib import Path
from _launcher import free_ram_gb

ROOT = Path(__file__).resolve().parent
CLIENT_DIR = ROOT / "build" / "record" / "client"
MODDED_CLIENT_DIR = ROOT / "build" / "record" / "client-modded"
CONSOLE_LOG = CLIENT_DIR / "live-console.txt"
DIGEST_FILE = CLIENT_DIR / "steve-digest.txt"
STOP_LIVE = CLIENT_DIR / "stop.live"
STOP_WATCHDOG = CLIENT_DIR / "stop.watchdog"
JOURNAL_URL = "http://127.0.0.1:18485/journal.json"
MIN_MODPACK_RAM_GB = 7.5

ACTION_RE = re.compile(r"(?:Steve|Alden|[A-Z][a-zA-Z0-9_]+) \S+ action=(\S+)(?: goal=\[(.*?)\])? ms=(\d+)")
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


def write_digest(
    start_ts: float,
    restarts: int,
    live_running: bool,
    modpack: bool = False,
    active_client_dir: Path | None = None,
    bot_name: str = "Steve",
) -> None:
    CLIENT_DIR.mkdir(parents=True, exist_ok=True)
    now = datetime.datetime.now().strftime("%Y-%m-%d %H:%M:%S")
    uptime_min = int((time.time() - start_ts) // 60)
    j = fetch_journal()
    cdir = active_client_dir or (MODDED_CLIENT_DIR if modpack else CLIENT_DIR)
    console_path = cdir / "live-console.txt"
    lines = tail_lines(console_path, 400)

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
        if "model request failed" in line or "long think failed" in line or "Exception" in line:
            errors.append(line.strip()[-110:])

    avg_ms = int(sum(ms_samples) / len(ms_samples)) if ms_samples else 0
    mode_tag = "MODDED" if modpack else "VANILLA"
    display_name = (j.get("name") if j else None) or bot_name
    out: list[str] = [
        f"# {display_name} Live Digest ({now}) [{mode_tag}]",
        f"Status: {'LIVE' if live_running else 'PAUSED/STARTING'} | Uptime: {uptime_min}m | Restarts: {restarts} | ModelAvg: {avg_ms}ms | RecentLoopAlerts: {loop_alerts}",
    ]

    if j:
        inv = j.get("inventory") or {}
        inv_str = ", ".join(f"{k}:{v}" for k, v in list(inv.items())[:14]) or "(empty)"
        out.append(
            f"State: Day {j.get('day','?')} | Pos ({j.get('position','?')}) | HP {j.get('health','?')} | Food {j.get('food','?')} | "
            f"Armor {j.get('armor',0)} | Shield {j.get('shield',False)} | K/D {j.get('kills',0)}/{j.get('deaths',0)} | Model {j.get('model','?')} ({j.get('modelId','')})"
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
    parser = argparse.ArgumentParser(description="24/7 local companion Live watchdog.")
    parser.add_argument("--modpack", action="store_true", help="Launch modded Dungeon Heroes PLUS Dev world with automatic vanilla fallback.")
    parser.add_argument("--force-modpack", action="store_true", help="Do not fall back to vanilla on low physical RAM (e.g. when Ollama mmaps weights).")
    parser.add_argument("--name", default=os.environ.get("STEVE_NAME", "Steve"), help="Bot username & persona name.")
    parser.add_argument("--world", default=os.environ.get("STEVE_WORLD", ""), help="Isolated world folder suffix (e.g. alden).")
    parser.add_argument("--seed", default=os.environ.get("STEVE_SEED", "1"), help="World level-seed.")
    parser.add_argument("--keep-inventory", action="store_true", help="Enable keepInventory true.")
    args = parser.parse_args()
    want_modpack = args.modpack or os.environ.get("STEVE_MODPACK", "").lower() in ("1", "true", "yes")
    active_modpack = want_modpack
    modpack_quick_fails = 0
    world_suffix = args.world.strip()
    bot_name = args.name.strip() or "Steve"

    def current_client_dir() -> Path:
        if world_suffix:
            return ROOT / "build" / "record" / f"client-{world_suffix}"
        return MODDED_CLIENT_DIR if active_modpack else CLIENT_DIR

    start_ts = time.time()
    restarts = 0
    proc: subprocess.Popen | None = None
    proc_started_ts = 0.0
    last_digest = 0.0

    print(f"[watchdog] Starting {bot_name} 24/7 watchdog (mode={'MODDED' if active_modpack else 'VANILLA'}, world='{world_suffix or 'default'}', digest -> {DIGEST_FILE})", flush=True)
    while not STOP_WATCHDOG.exists():
        cdir = current_client_dir()
        if STOP_LIVE.exists():
            if cdir != CLIENT_DIR and cdir.is_dir():
                (cdir / "stop.live").write_text("stop", encoding="utf-8")
            if proc is not None and proc.poll() is None:
                try:
                    proc.wait(timeout=45)
                except subprocess.TimeoutExpired:
                    proc.terminate()
            proc = None
        else:
            if proc is None or proc.poll() is not None:
                if proc is not None:
                    restarts += 1
                    lived_sec = time.time() - proc_started_ts
                    print(f"[watchdog] live.py exited ({proc.returncode}) after {int(lived_sec)}s; restarting (#{restarts})...", flush=True)
                    if active_modpack and not args.force_modpack and lived_sec < 120:
                        modpack_quick_fails += 1
                        if modpack_quick_fails >= 2:
                            print("[watchdog] Modpack failed twice quickly — automatically falling back to vanilla!", flush=True)
                            active_modpack = False
                    time.sleep(3)
                if active_modpack and not args.force_modpack:
                    avail = free_ram_gb()
                    if avail > 0 and avail < MIN_MODPACK_RAM_GB:
                        print(f"[watchdog] Only {avail:.1f} GB RAM free (< {MIN_MODPACK_RAM_GB} GB required for modpack); falling back to vanilla!", flush=True)
                        active_modpack = False
                cmd = [sys.executable, "-u", str(ROOT / "live.py"), "--name", bot_name, "--seed", str(args.seed)]
                if world_suffix:
                    cmd.extend(["--world", world_suffix])
                if args.keep_inventory:
                    cmd.append("--keep-inventory")
                if active_modpack:
                    cmd.append("--modpack")
                proc = subprocess.Popen(cmd, cwd=str(ROOT.parent))
                proc_started_ts = time.time()
                print(f"[watchdog] Launched {bot_name} {'modpack ' if active_modpack else ''}live.py (pid={proc.pid})", flush=True)

        now = time.time()
        if now - last_digest >= 30.0:
            write_digest(start_ts, restarts, proc is not None and proc.poll() is None, modpack=active_modpack, active_client_dir=current_client_dir(), bot_name=bot_name)
            last_digest = now
        time.sleep(2.0)

    print("[watchdog] stop.watchdog detected; stopping live.py cleanly...", flush=True)
    STOP_LIVE.write_text("stop", encoding="utf-8")
    cdir = current_client_dir()
    if cdir != CLIENT_DIR and cdir.is_dir():
        (cdir / "stop.live").write_text("stop", encoding="utf-8")
    if proc is not None and proc.poll() is None:
        try:
            proc.wait(timeout=15)
        except subprocess.TimeoutExpired:
            proc.terminate()
    STOP_WATCHDOG.unlink(missing_ok=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
