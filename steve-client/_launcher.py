"""Shared Fabric 1.21.1 client/server launch helpers for local Windows test harnesses."""
import json
import shutil
import subprocess
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent
PROJECT_ROOT = ROOT.parent
BASE = Path.home() / "curseforge/minecraft"
INSTALL = BASE / "Install"
DEV_SERVER = Path.home() / "Pantheon Mod development/test-server"
MODPACK_CLIENT_SRC = PROJECT_ROOT / "Steve Game"
JAVAW = INSTALL / "runtime/java-runtime-delta/windows-x64/java-runtime-delta/bin/javaw.exe"
JAVA = DEV_SERVER / "jre21/bin/java.exe"
SERVER_JAR = DEV_SERVER / ".fabric/server/1.21.1-server.jar"
MODDED_SERVER_JAR = DEV_SERVER / "fabric-server-launch.jar"
STEVE_UUID = "00000000000000000000000000000001"


def free_ram_gb() -> float:
    """Returns currently available Windows physical RAM in GiB (0.0 if unavailable)."""
    try:
        import ctypes

        class MEMORYSTATUSEX(ctypes.Structure):
            _fields_ = [
                ("dwLength", ctypes.c_ulong),
                ("dwMemoryLoad", ctypes.c_ulong),
                ("ullTotalPhys", ctypes.c_ulonglong),
                ("ullAvailPhys", ctypes.c_ulonglong),
                ("ullTotalPageFile", ctypes.c_ulonglong),
                ("ullAvailPageFile", ctypes.c_ulonglong),
                ("ullTotalVirtual", ctypes.c_ulonglong),
                ("ullAvailVirtual", ctypes.c_ulonglong),
                ("ullAvailExtendedVirtual", ctypes.c_ulonglong),
            ]

        stat = MEMORYSTATUSEX()
        stat.dwLength = ctypes.sizeof(MEMORYSTATUSEX)
        if ctypes.windll.kernel32.GlobalMemoryStatusEx(ctypes.byref(stat)):
            return stat.ullAvailPhys / (1024 ** 3)
    except Exception:
        pass
    return 0.0


def _ensure_junction(link: Path, target: Path) -> None:
    if not target.exists():
        return
    if link.exists() or link.is_symlink():
        return
    subprocess.run(
        ["cmd", "/c", "mklink", "/J", str(link), str(target)],
        check=True,
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
    )


def prepare_modded_client(client_dir: Path, options: str, include_viewer: bool = False) -> tuple[dict, dict]:
    """Prepares an isolated modded Fabric client directory using Steve Game's modpack + latest Steve JAR."""
    client_dir.mkdir(parents=True, exist_ok=True)
    mods_dir = client_dir / "mods"
    mods_dir.mkdir(parents=True, exist_ok=True)
    if include_viewer:
        (client_dir / "stop.live").unlink(missing_ok=True)
        shutil.copy(ROOT / "viewer.html", client_dir)
    game = load_version("1.21.1")
    loader = load_version("fabric-loader-0.19.3-1.21.1")
    paths = build_classpath(game, loader)
    (client_dir / "classpath").write_text(
        '-cp "' + ";".join(p.as_posix() for p in paths) + '"', encoding="utf-8"
    )
    (client_dir / "options.txt").write_text(options, encoding="utf-8")
    for sub in ("config", "defaultconfigs", "resourcepacks"):
        _ensure_junction(client_dir / sub, MODPACK_CLIENT_SRC / sub)
    # Sync modpack JARs (removing any stale steve/Steve copies, background FPS throttle, & unused shader pipeline; we copy freshly built Steve + probe JARs below).
    for old_jar in list(mods_dir.glob("*.jar")):
        low = old_jar.name.lower()
        if low.startswith("steve") or low.startswith("dynamic-fps") or low.startswith("iris-"):
            old_jar.unlink(missing_ok=True)
    src_mods = MODPACK_CLIENT_SRC / "mods"
    if src_mods.is_dir():
        for jar in src_mods.glob("*.jar"):
            low = jar.name.lower()
            if low.startswith("steve") or low.startswith("dynamic-fps") or low.startswith("iris-"):
                continue
            dst = mods_dir / jar.name
            if not dst.exists() or dst.stat().st_size != jar.stat().st_size:
                shutil.copy2(jar, dst)
    shutil.copy(ROOT / "build/libs/Steve-Client-0.1.0.jar", mods_dir / "Steve-Client-0.1.0.jar")
    shutil.copy(ROOT / "build/probe.jar", mods_dir / "probe.jar")
    return game, loader


def prepare_modded_server(server_dir: Path, properties: str) -> None:
    """Prepares a separate non-destructive modded Fabric server directory (preserves vanilla world!)."""
    server_dir.mkdir(parents=True, exist_ok=True)
    shutil.copy(DEV_SERVER / "eula.txt", server_dir)
    shutil.copy2(MODDED_SERVER_JAR, server_dir / "fabric-server-launch.jar")
    for sub in ("mods", "config", "datapacks", "defaultconfigs", "global_packs", "libraries", ".fabric"):
        _ensure_junction(server_dir / sub, DEV_SERVER / sub)
    (server_dir / "server.properties").write_text(properties, encoding="utf-8")


def load_version(name: str) -> dict:
    return json.loads((INSTALL / f"versions/{name}/{name}.json").read_text(encoding="utf-8"))


def build_classpath(game: dict, loader: dict) -> list[Path]:
    paths: list[Path] = []
    for lib in loader["libraries"]:
        group, name, ver = lib["name"].split(":")
        paths.append(INSTALL / "libraries" / group.replace(".", "/") / name / ver / f"{name}-{ver}.jar")
    for lib in game["libraries"]:
        if "rules" in lib and not any(r.get("os", {}).get("name") == "windows" for r in lib["rules"]):
            continue
        if "arm64" in lib["name"] or "windows-x86" in lib["name"]:
            continue
        paths.append(INSTALL / "libraries" / lib["downloads"]["artifact"]["path"])
    paths.append(INSTALL / "versions/1.21.1/1.21.1.jar")
    missing = [p for p in paths if not p.is_file()]
    assert not missing, f"Missing Minecraft/Fabric libraries: {missing}"
    return paths


def prepare_client(client_dir: Path, options: str, include_viewer: bool = False) -> tuple[dict, dict]:
    (client_dir / "mods").mkdir(parents=True, exist_ok=True)
    if include_viewer:
        (client_dir / "stop.live").unlink(missing_ok=True)
        shutil.copy(ROOT / "viewer.html", client_dir)
    game = load_version("1.21.1")
    loader = load_version("fabric-loader-0.19.3-1.21.1")
    paths = build_classpath(game, loader)
    (client_dir / "classpath").write_text(
        '-cp "' + ";".join(p.as_posix() for p in paths) + '"', encoding="utf-8"
    )
    (client_dir / "options.txt").write_text(options, encoding="utf-8")
    fabric_api = next((BASE / "Instances/Dungeon Heroes PLUS Dev/mods").glob("fabric-api-*.jar"))
    shutil.copy(fabric_api, client_dir / "mods")
    shutil.copy(ROOT / "build/libs/Steve-Client-0.1.0.jar", client_dir / "mods/steve.jar")
    shutil.copy(ROOT / "build/probe.jar", client_dir / "mods/probe.jar")
    return game, loader


def prepare_server(server_dir: Path, properties: str) -> None:
    server_dir.mkdir(parents=True, exist_ok=True)
    shutil.copy(DEV_SERVER / "eula.txt", server_dir)
    (server_dir / "server.properties").write_text(properties, encoding="utf-8")


def wait_for_server(proc: subprocess.Popen, log_path: Path, timeout_sec: int = 120) -> None:
    for _ in range(timeout_sec):
        if proc.poll() is not None:
            raise RuntimeError(f"Server exited early with code {proc.returncode}")
        if "Done (" in log_path.read_text(errors="replace"):
            return
        time.sleep(1)
    raise TimeoutError("Timed out waiting for local Fabric server to start")


def client_cmd(
    java_exe: Path,
    xmx: str,
    jvm_args: list[str],
    game: dict,
    loader: dict,
    client_dir: Path,
    username: str,
    width: int,
    height: int,
    port: int,
) -> list:
    return [
        java_exe,
        "-Xms512M",
        f"-Xmx{xmx}",
        "-XX:+UseG1GC",
        "-XX:MaxGCPauseMillis=40",
        "-XX:+UseStringDeduplication",
        *jvm_args,
        "@classpath",
        loader["mainClass"],
        "--version", "1.21.1",
        "--gameDir", client_dir,
        "--assetsDir", INSTALL / "assets",
        "--assetIndex", game["assetIndex"]["id"],
        "--username", username,
        "--accessToken", "0",
        "--uuid", STEVE_UUID,
        "--width", str(width),
        "--height", str(height),
        "--quickPlayMultiplayer", f"127.0.0.1:{port}",
    ]
