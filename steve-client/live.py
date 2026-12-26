"""Continuous third-person gameplay with read-only local viewer for this Windows development machine."""
import os
import subprocess
import threading
import time
from _launcher import JAVAW, ROOT, SERVER_JAR, client_cmd, prepare_client, prepare_server, wait_for_server

PORT = 25893
client = ROOT / "build/record/client"
server = ROOT / "build/record/server"

game, loader = prepare_client(
    client,
    "pauseOnLostFocus:false\njoinedFirstServer:true\nskipMultiplayerWarning:true\n"
    "onboardAccessibility:false\nrenderDistance:8\nmaxFps:60\nfullscreen:false\n"
    "guiScale:2\ntutorialStep:none\n",
    include_viewer=True,
)
difficulty = os.environ.get("STEVE_DIFFICULTY", "hard")
prepare_server(
    server,
    f"server-ip=127.0.0.1\nserver-port={PORT}\nonline-mode=false\n"
    "enforce-secure-profile=false\nlevel-type=minecraft:normal\nlevel-seed=1\n"
    f"spawn-protection=0\ndifficulty={difficulty}\nview-distance=8\nsimulation-distance=6\n",
)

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
        [JAVAW, "-Xmx2G", "-jar", SERVER_JAR, "nogui"],
        cwd=server, stdin=subprocess.PIPE, stdout=log, stderr=subprocess.STDOUT,
    )
    try:
        wait_for_server(srv, server_log)
        threading.Thread(target=watch_server_commands, args=(srv, cmd_file), daemon=True).start()
        with (client / "live-console.txt").open("w") as out:
            run = subprocess.run(
                client_cmd(JAVAW, "3G", jvm_args, game, loader, client, "Steve", 1280, 720, PORT),
                cwd=client, stdout=out, stderr=subprocess.STDOUT, timeout=None,
            )
        print("Client exit", run.returncode)
        run.check_returncode()
    finally:
        if srv.poll() is None:
            srv.communicate(b"stop\n", timeout=40)
