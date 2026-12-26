"""Five-minute third-person gameplay window demo for this Windows development machine."""
import subprocess
from _launcher import JAVAW, ROOT, SERVER_JAR, client_cmd, prepare_client, prepare_server, wait_for_server

PORT = 25892
client = ROOT / "build/window-demo/client"
server = ROOT / "build/window-demo/server"

game, loader = prepare_client(
    client,
    "pauseOnLostFocus:false\njoinedFirstServer:true\nskipMultiplayerWarning:true\n"
    "onboardAccessibility:false\nrenderDistance:8\nmaxFps:60\nfullscreen:false\n"
    "guiScale:2\ntutorialStep:none\n",
)
prepare_server(
    server,
    f"server-ip=127.0.0.1\nserver-port={PORT}\nonline-mode=false\n"
    "enforce-secure-profile=false\nlevel-type=minecraft:flat\nlevel-seed=54321\n"
    "spawn-protection=0\ndifficulty=peaceful\nview-distance=8\nsimulation-distance=6\n",
)

server_log = server / "console.txt"
with server_log.open("w") as log:
    srv = subprocess.Popen(
        [JAVAW, "-Xmx2G", "-jar", SERVER_JAR, "nogui"],
        cwd=server, stdin=subprocess.PIPE, stdout=log, stderr=subprocess.STDOUT,
    )
    try:
        wait_for_server(srv, server_log)
        with (client / "console.txt").open("w") as out:
            run = subprocess.run(
                client_cmd(JAVAW, "3G", ["-Dsteve.demo=true"], game, loader, client, "Steve", 1280, 720, PORT),
                cwd=client, stdout=out, stderr=subprocess.STDOUT, timeout=470,
            )
        print("Client exit", run.returncode)
        run.check_returncode()
    finally:
        if srv.poll() is None:
            srv.communicate(b"stop\n", timeout=40)
