"""Isolated loopback integration check for this Windows development machine."""
import subprocess
from _launcher import JAVA, ROOT, SERVER_JAR, client_cmd, prepare_client, prepare_server, wait_for_server

PORT = 25887
client = ROOT / "build/smoke/client"
server = ROOT / "build/smoke/server"

game, loader = prepare_client(
    client,
    "pauseOnLostFocus:false\njoinedFirstServer:true\nskipMultiplayerWarning:true\n"
    "onboardAccessibility:false\nrenderDistance:4\nmaxFps:40\n",
)
prepare_server(
    server,
    f"server-ip=127.0.0.1\nserver-port={PORT}\nonline-mode=false\n"
    "enforce-secure-profile=false\nlevel-type=minecraft:flat\nspawn-protection=0\n"
    "difficulty=peaceful\nview-distance=4\nsimulation-distance=4\n",
)

server_log = server / "console.txt"
with server_log.open("w") as log:
    srv = subprocess.Popen(
        [JAVA, "-Xmx1G", "-jar", SERVER_JAR, "nogui"],
        cwd=server, stdin=subprocess.PIPE, stdout=log, stderr=subprocess.STDOUT,
    )
    friend = None
    try:
        wait_for_server(srv, server_log)
        friend = subprocess.Popen(["node", ROOT / "friend-test.js"], cwd=client)
        with (client / "console.txt").open("w") as out:
            run = subprocess.run(
                client_cmd(JAVA, "2G", [], game, loader, client, "SteveProbe", 640, 400, PORT),
                cwd=client, stdout=out, stderr=subprocess.STDOUT, timeout=135,
            )
        print("Client exit", run.returncode)
        assert friend.wait(timeout=5) == 0
        assert "STEVE WALK PASS" in (client / "console.txt").read_text(errors="replace")
    finally:
        if friend and friend.poll() is None:
            friend.terminate()
        if srv.poll() is None:
            srv.communicate(b"stop\n", timeout=40)
