"""Offline build using the existing Pantheon development caches on this PC."""
from pathlib import Path
import os
import shutil
import subprocess
import sys
import tempfile
import zipfile

root = Path(__file__).resolve().parent
os.chdir(root)
dev = Path.home() / "Pantheon Mod development"
server = dev / "test-server"
jdk = server / "jre21/bin"
cache = Path.home() / ".gradle/caches"
loom = cache / "fabric-loom"
mc = next((loom / "minecraftMaven/net/minecraft/minecraft-merged").glob("1.21.1-*/*.jar"))
api = [p for p in (dev / "pantheon-parry/.gradle/loom-cache/remapped_mods").rglob("fabric-*.jar") if "sources" not in p.name]
libs = list((server / "libraries").rglob("*.jar"))
tools = [next((cache / "modules-2/files-2.1/net.fabricmc" / name).rglob("*.jar")) for name in ("tiny-remapper", "mapping-io")]
mapping = next((loom / "1.21.1").glob("*/mappings.tiny"))


def cp(paths):
    return os.pathsep.join(map(str, paths))


def run(exe, *args):
    subprocess.run([jdk / (exe + ".exe"), *args], check=True)


def main():
    Path("build/libs").mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir="build") as d:
        work = Path(d)
        out = work / "classes"
        out.mkdir()
        args = work / "args"
        args.write_text('-encoding UTF-8 -proc:none -classpath "' + cp([mc, *api, *libs]).replace("\\", "/") + '"')
        run("javac", "@" + str(args), "-d", out, *Path("src").rglob("*.java"))
        run("java", "-ea", "-cp", cp([out, *libs]), "companion.BrainTest")
        with zipfile.ZipFile(work / "dev.jar", "w") as jar:
            jar.write("src/main/resources/fabric.mod.json", "fabric.mod.json")
            for p in out.rglob("*.class"):
                if not p.name.startswith("BrainTest"):
                    jar.write(p, p.relative_to(out))
        run(
            "java", "-cp", cp([*tools, *libs]), "net.fabricmc.tinyremapper.Main",
            work / "dev.jar", work / "prod.jar", mapping, "named", "intermediary",
            mc, *[p for p in api if any(x in p.name for x in ("lifecycle-events", "message-api", "key-binding", "api-base"))],
        )
        prod_jar = Path("build/libs/Steve-Client-0.1.0.jar")
        with zipfile.ZipFile(work / "prod.jar") as source, zipfile.ZipFile(prod_jar, "w") as prod, zipfile.ZipFile("build/probe.jar", "w") as probe:
            for name in source.namelist():
                data = source.read(name)
                if name == "fabric.mod.json":
                    probe.writestr(name, data.replace(b"steve_companion", b"steve_test").replace(b"companion.Steve", b"companion.Probe"))
                (probe if name.startswith("companion/Probe") else prod).writestr(name, data)

    if "--install" in sys.argv:
        target = root.parent / "Steve Game/mods/Steve-Client-0.1.0.jar"
        if target.parent.is_dir():
            shutil.copy2("build/libs/Steve-Client-0.1.0.jar", target)
            print(f"Synced mod JAR -> {target}")


if __name__ == "__main__":
    main()
