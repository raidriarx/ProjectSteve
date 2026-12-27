"""Continuous third-person gameplay with read-only local viewer for this Windows development machine.

Supports vanilla mode (default, `build/record/server` + `build/record/client`) and non-destructive
modpack mode (`--modpack` or `STEVE_MODPACK=1`, `build/record/server-modded` + `build/record/client-modded`)
while keeping the exact same `http://127.0.0.1:18485/` live viewer endpoint.
"""
import argparse
import os
import subprocess
import threading
import time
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


def main() -> int:
    parser = argparse.ArgumentParser(description="Run Steve Live local server + client.")
    parser.add_argument("--modpack", action="store_true", help="Launch in isolated modded Dungeon Heroes PLUS Dev world.")
    args = parser.parse_args()
    modpack = args.modpack or os.environ.get("STEVE_MODPACK", "").lower() in ("1", "true", "yes")

    client = ROOT / ("build/record/client-modded" if modpack else "build/record/client")
    server = ROOT / ("build/record/server-modded" if modpack else "build/record/server")
    options = (
        "pauseOnLostFocus:false\njoinedFirstServer:true\nskipMultiplayerWarning:true\n"
        "onboardAccessibility:false\nrenderDistance:8\nmaxFps:60\nfullscreen:false\n"
        "guiScale:2\ntutorialStep:none\n"
    )
    difficulty = os.environ.get("STEVE_DIFFICULTY", "hard")
    server_props = (
        f"server-ip=127.0.0.1\nserver-port={PORT}\nonline-mode=false\n"
        "enforce-secure-profile=false\nlevel-type=minecraft:normal\nlevel-seed=1\n"
        f"spawn-protection=0\ndifficulty={difficulty}\nview-distance=8\nsimulation-distance=6\n"
    )

    if modpack:
        game, loader = prepare_modded_client(client, options, include_viewer=True)
        prepare_modded_server(server, server_props)
        server_cmd = [
            JAVAW, "-Xms1G", "-Xmx4G", "-XX:+UseG1GC", "-XX:MaxGCPauseMillis=50",
            "-jar", str(server / "fabric-server-launch.jar"), "nogui",
        ]
        client_xmx = os.environ.get("STEVE_CLIENT_XMX", "4G")
        boot_timeout = 240
    else:
        game, loader = prepare_client(client, options, include_viewer=True)
        prepare_server(server, server_props)
        server_cmd = [JAVAW, "-Xmx2G", "-jar", SERVER_JAR, "nogui"]
        client_xmx = os.environ.get("STEVE_CLIENT_XMX", "3G")
        boot_timeout = 120

    jvm_args = ["-Dsteve.demo=true", "-Dsteve.live=true"]
    if os.environ.get("STEVE_VISION", "").lower() in ("1", "true", "yes"):
        jvm_args.append("-Dsteve.vision=true")
    if os.environ.get("STEVE_MODEL"):
        jvm_args.append(f"-Dsteve.model={os.environ['STEVE_MODEL']}")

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
            # Ensure keepInventory true on modded or when requested via STEVE_KEEP_INVENTORY.
            if modpack or os.environ.get("STEVE_KEEP_INVENTORY", "").lower() in ("1", "true", "yes"):
                if srv.stdin:
                    srv.stdin.write(b"gamerule keepInventory true\n")
                    srv.stdin.flush()
            threading.Thread(target=watch_server_commands, args=(srv, cmd_file), daemon=True).start()
            with (client / "live-console.txt").open("w") as out:
                run = subprocess.run(
                    client_cmd(JAVAW, client_xmx, jvm_args, game, loader, client, "Steve", 1280, 720, PORT),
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
