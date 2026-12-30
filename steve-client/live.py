"""Continuous third-person gameplay with read-only local viewer for this Windows development machine.

Supports:
- Default vanilla world (`build/record/server` + `build/record/client`)
- Isolated named worlds via `--world <id> --name <BotName> --seed <seed>` (e.g. Alden on a fresh inland world)
- Non-destructive modpack mode (`--modpack` or `STEVE_MODPACK=1`, `build/record/server-modded` + `build/record/client-modded`)
while keeping the exact same `http://127.0.0.1:18485/` live viewer endpoint.
"""
import argparse
import json
import os
import subprocess
import threading
import time
import urllib.request
from _launcher import (
    JAVAW,
    ROOT,
    SERVER_JAR,
    client_cmd,
    prepare_client,
    prepare_modded_client,
    prepare_modded_server,
    prepare_server,
    wait_for_server,
)

PORT = 25893


def detect_best_local_model() -> str:
    """Auto-selects qwen3-vl:8b if installed in local Ollama, falling back to qwen3-vl:4b."""
    if os.environ.get("STEVE_MODEL"):
        return os.environ["STEVE_MODEL"]
    try:
        data = json.loads(urllib.request.urlopen("http://127.0.0.1:11434/api/tags", timeout=4).read())
        names = [m.get("name", "") for m in data.get("models", [])]
        for pref in ("qwen3-vl:8b", "qwen3-vl:8b-instruct", "qwen3:8b", "qwen3-vl:4b"):
            if pref in names:
                return pref
    except Exception:
        pass
    return "qwen3-vl:4b"


def main() -> int:
    parser = argparse.ArgumentParser(description="Run local Minecraft AI companion server + client.")
    parser.add_argument("--modpack", action="store_true", help="Launch in isolated modded Dungeon Heroes PLUS Dev world.")
    parser.add_argument("--name", default=os.environ.get("STEVE_NAME", "Steve"), help="Bot username & persona name.")
    parser.add_argument("--world", default=os.environ.get("STEVE_WORLD", ""), help="Isolated world folder suffix (e.g. alden).")
    parser.add_argument("--seed", default=os.environ.get("STEVE_SEED", "1"), help="World level-seed.")
    parser.add_argument("--keep-inventory", action="store_true", help="Enable gamerule keepInventory true on boot.")
    args = parser.parse_args()
    modpack = args.modpack or os.environ.get("STEVE_MODPACK", "").lower() in ("1", "true", "yes")
    keep_inv = args.keep_inventory or modpack or os.environ.get("STEVE_KEEP_INVENTORY", "").lower() in ("1", "true", "yes")
    bot_name = args.name.strip() or "Steve"
    suffix = f"-{args.world.strip()}" if args.world.strip() else ("-modded" if modpack else "")

    client = ROOT / f"build/record/client{suffix}"
    server = ROOT / f"build/record/server{suffix}"
    render_dist = 6 if modpack else 8
    view_dist = 6 if modpack else 8
    sim_dist = 5 if modpack else 6
    win_w, win_h = (960, 540) if modpack else (1280, 720)
    options = (
        "pauseOnLostFocus:false\njoinedFirstServer:true\nskipMultiplayerWarning:true\n"
        f"onboardAccessibility:false\nautoJump:false\nrenderDistance:{render_dist}\nmaxFps:60\nfullscreen:false\n"
        "guiScale:2\ntutorialStep:none\n"
    )
    difficulty = os.environ.get("STEVE_DIFFICULTY", "hard")
    server_props = (
        f"server-ip=127.0.0.1\nserver-port={PORT}\nonline-mode=false\n"
        f"enforce-secure-profile=false\nlevel-type=minecraft:normal\nlevel-seed={args.seed}\n"
        f"spawn-protection=0\ndifficulty={difficulty}\nview-distance={view_dist}\nsimulation-distance={sim_dist}\n"
    )

    if modpack:
        game, loader = prepare_modded_client(client, options, include_viewer=True)
        prepare_modded_server(server, server_props)
        server_xmx = os.environ.get("STEVE_SERVER_XMX", "2560M")
        server_cmd = [
            JAVAW, "-Xms512M", f"-Xmx{server_xmx}", "-XX:+UseG1GC", "-XX:MaxGCPauseMillis=40",
            "-XX:+UseStringDeduplication",
            "-jar", str(server / "fabric-server-launch.jar"), "nogui",
        ]
        client_xmx = os.environ.get("STEVE_CLIENT_XMX", "2816M")
        boot_timeout = 240
    else:
        game, loader = prepare_client(client, options, include_viewer=True)
        prepare_server(server, server_props)
        server_cmd = [JAVAW, "-Xmx2G", "-jar", SERVER_JAR, "nogui"]
        client_xmx = os.environ.get("STEVE_CLIENT_XMX", "3G")
        boot_timeout = 120

    model = detect_best_local_model()
    jvm_args = [
        "-Dsteve.demo=true",
        "-Dsteve.live=true",
        f"-Dsteve.name={bot_name}",
        f"-Dsteve.model={model}",
    ]
    if os.environ.get("STEVE_THINK_MODEL"):
        jvm_args.append(f"-Dsteve.thinkModel={os.environ['STEVE_THINK_MODEL']}")
    if os.environ.get("STEVE_VISION", "").lower() in ("1", "true", "yes"):
        jvm_args.append("-Dsteve.vision=true")

    def watch_server_commands(srv: subprocess.Popen, cmd_file):
        while srv.poll() is None:
            if cmd_file.is_file():
                try:
                    lines = cmd_file.read_text(encoding="utf-8-sig").splitlines()
                    cmd_file.unlink(missing_ok=True)
                    for line in lines:
                        line = line.strip()
                        if line and srv.stdin:
                            srv.stdin.write((line + "\n").encode("utf-8"))
                            srv.stdin.flush()
                except OSError:
                    pass
            time.sleep(0.5)

    server_log = server / "live-console.txt"
    cmd_file = server / "cmd.live"
    with server_log.open("w") as log:
        srv = subprocess.Popen(
            server_cmd,
            cwd=server, stdin=subprocess.PIPE, stdout=log, stderr=subprocess.STDOUT,
        )
        try:
            wait_for_server(srv, server_log, timeout_sec=boot_timeout)
            if keep_inv and srv.stdin:
                srv.stdin.write(b"gamerule keepInventory true\n")
                srv.stdin.flush()
            threading.Thread(target=watch_server_commands, args=(srv, cmd_file), daemon=True).start()
            with (client / "live-console.txt").open("w") as out:
                run = subprocess.run(
                    client_cmd(JAVAW, client_xmx, jvm_args, game, loader, client, bot_name, win_w, win_h, PORT),
                    cwd=client, stdout=out, stderr=subprocess.STDOUT, timeout=None,
                )
            print("Client exit", run.returncode)
            run.check_returncode()
        finally:
            if srv.poll() is None:
                srv.communicate(b"stop\n", timeout=40)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
