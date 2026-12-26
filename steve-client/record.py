"""Five-minute third-person gameplay recorder for this Windows development machine."""
import os
import shutil
import subprocess
from _launcher import JAVAW, ROOT, SERVER_JAR, client_cmd, prepare_client, prepare_server, wait_for_server


def find_ffmpeg() -> str:
    env_bin = os.environ.get("STEVE_FFMPEG")
    if env_bin:
        return env_bin
    found = shutil.which("ffmpeg")
    if found:
        return found
    try:
        import imageio_ffmpeg
        return imageio_ffmpeg.get_ffmpeg_exe()
    except ImportError as exc:
        raise RuntimeError("Install ffmpeg or imageio-ffmpeg, or set STEVE_FFMPEG") from exc


PORT = 25893
client = ROOT / "build/record/client"
server = ROOT / "build/record/server"

game, loader = prepare_client(
    client,
    "pauseOnLostFocus:false\njoinedFirstServer:true\nskipMultiplayerWarning:true\n"
    "onboardAccessibility:false\nrenderDistance:8\nmaxFps:60\nfullscreen:false\nguiScale:2\n",
)
prepare_server(
    server,
    f"server-ip=127.0.0.1\nserver-port={PORT}\nonline-mode=false\n"
    "enforce-secure-profile=false\nlevel-type=minecraft:normal\nlevel-seed=1\n"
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
        jvm_args = ["-Dsteve.demo=true", f"-Dsteve.ffmpeg={find_ffmpeg()}"]
        with (client / "console.txt").open("w") as out:
            run = subprocess.run(
                client_cmd(JAVAW, "3G", jvm_args, game, loader, client, "Steve", 1280, 720, PORT),
                cwd=client, stdout=out, stderr=subprocess.STDOUT, timeout=470,
            )
        print("Client exit", run.returncode)
        assert "DEMO COMPLETE" in (client / "console.txt").read_text(errors="replace")
    finally:
        if srv.poll() is None:
            srv.communicate(b"stop\n", timeout=40)
