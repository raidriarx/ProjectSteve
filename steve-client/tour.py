"""Launch a manual Creative + Operator Minecraft client (`rxdr`) on Steve's saved world to tour his base."""
import subprocess
import threading
import time
from pathlib import Path
from _launcher import (
    INSTALL,
    JAVAW,
    ROOT,
    SERVER_JAR,
    build_classpath,
    load_version,
    prepare_server,
    wait_for_server,
)

PORT = 25893
TOUR_UUID = "00000000000000000000000000000002"
USERNAME = "rxdr"


def prepare_tour_client(client_dir: Path) -> tuple[dict, dict]:
    (client_dir / "mods").mkdir(parents=True, exist_ok=True)
    game = load_version("1.21.1")
    loader = load_version("fabric-loader-0.19.3-1.21.1")
    paths = build_classpath(game, loader)
    (client_dir / "classpath").write_text(
        '-cp "' + ";".join(p.as_posix() for p in paths) + '"', encoding="utf-8"
    )
    options = (
        "pauseOnLostFocus:false\njoinedFirstServer:true\nskipMultiplayerWarning:true\n"
        "onboardAccessibility:false\nrenderDistance:12\nmaxFps:120\nfullscreen:false\n"
        "guiScale:2\ntutorialStep:none\n"
    )
    (client_dir / "options.txt").write_text(options, encoding="utf-8")
    return game, loader


def grant_creative_on_join(srv: subprocess.Popen, log_path: Path) -> None:
    granted = False
    while srv.poll() is None and not granted:
        try:
            text = log_path.read_text(errors="replace")
            if f"{USERNAME} joined the game" in text:
                time.sleep(1.0)
                if srv.stdin:
                    for cmd in (
                        f"op {USERNAME}",
                        f"gamemode creative {USERNAME}",
                        f"tp {USERNAME} 145 78 185",
                    ):
                        srv.stdin.write((cmd + "\n").encode("utf-8"))
                    srv.stdin.flush()
                print(f"[tour] Granted OP + Creative and teleported {USERNAME} above Steve's base (145, 78, 185).")
                granted = True
                break
        except OSError:
            pass
        time.sleep(0.5)


def main() -> int:
    server = ROOT / "build/record/server"
    client = ROOT / "build/record/client-tour"
    server_props = (
        f"server-ip=127.0.0.1\nserver-port={PORT}\nonline-mode=false\n"
        "enforce-secure-profile=false\nlevel-type=minecraft:normal\nlevel-seed=1\n"
        "spawn-protection=0\ndifficulty=hard\nview-distance=12\nsimulation-distance=8\n"
    )
    game, loader = prepare_tour_client(client)
    prepare_server(server, server_props)

    server_log = server / "tour-server.txt"
    server_cmd = [JAVAW, "-Xmx2G", "-jar", SERVER_JAR, "nogui"]
    client_args = [
        JAVAW,
        "-Xmx3G",
        "@classpath",
        loader["mainClass"],
        "--version", "1.21.1",
        "--gameDir", client,
        "--assetsDir", INSTALL / "assets",
        "--assetIndex", game["assetIndex"]["id"],
        "--username", USERNAME,
        "--accessToken", "0",
        "--uuid", TOUR_UUID,
        "--width", "1280",
        "--height", "720",
        "--quickPlayMultiplayer", f"127.0.0.1:{PORT}",
    ]

    with server_log.open("w", encoding="utf-8") as log:
        srv = subprocess.Popen(
            server_cmd, cwd=server, stdin=subprocess.PIPE, stdout=log, stderr=subprocess.STDOUT
        )
        try:
            print("[tour] Starting Steve's saved world server...")
            wait_for_server(srv, server_log, timeout_sec=120)
            if srv.stdin:
                srv.stdin.write(f"op {USERNAME}\n".encode("utf-8"))
                srv.stdin.flush()
            threading.Thread(target=grant_creative_on_join, args=(srv, server_log), daemon=True).start()
            print(f"[tour] Launching Minecraft 1.21.1 as {USERNAME} (Creative + OP)...")
            with (client / "tour-client.txt").open("w", encoding="utf-8") as out:
                run = subprocess.run(client_args, cwd=client, stdout=out, stderr=subprocess.STDOUT)
            print(f"[tour] Client exited ({run.returncode}); saving and stopping server...")
        finally:
            if srv.poll() is None:
                srv.communicate(b"stop\n", timeout=40)
            print("[tour] Server cleanly stopped.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
