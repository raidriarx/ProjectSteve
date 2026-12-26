"""Five-minute third-person gameplay demo for this Windows development machine."""
import json, shutil, subprocess, time
from pathlib import Path
root=Path(__file__).resolve().parent
base=Path.home()/"curseforge/minecraft"
install=base/"Install"
src=Path.home()/"Pantheon Mod development/test-server"
java=install/"runtime/java-runtime-delta/windows-x64/java-runtime-delta/bin/javaw.exe"
client=root/"build/record/client"
server=root/"build/record/server"
(client/"mods").mkdir(parents=True,exist_ok=True)
server.mkdir(exist_ok=True)
def version(v):
    return json.loads((install/f"versions/{v}/{v}.json").read_text())
game=version("1.21.1")
loader=version("fabric-loader-0.19.3-1.21.1")
paths=[]
for lib in loader["libraries"]:
    group,name,v=lib["name"].split(":")
    paths.append(install/"libraries"/group.replace(".","/")/name/v/f"{name}-{v}.jar")
for lib in game["libraries"]:
    if "rules" in lib and not any(r.get("os",{}).get("name")=="windows" for r in lib["rules"]): continue
    if "arm64" in lib["name"] or "windows-x86" in lib["name"]: continue
    paths.append(install/"libraries"/lib["downloads"]["artifact"]["path"])
paths.append(install/"versions/1.21.1/1.21.1.jar")
missing=[p for p in paths if not p.is_file()]
assert not missing,missing
(client/"classpath").write_text('-cp "'+';'.join(p.as_posix() for p in paths)+'"')
(client/"options.txt").write_text("pauseOnLostFocus:false\njoinedFirstServer:true\nskipMultiplayerWarning:true\nonboardAccessibility:false\nrenderDistance:8\nmaxFps:60\nfullscreen:false\nguiScale:2\n")
shutil.copy(next((base/"Instances/Dungeon Heroes PLUS Dev/mods").glob("fabric-api-*.jar")),client/"mods")
shutil.copy(root/"build/libs/Steve-Client-0.1.0.jar",client/"mods/steve.jar")
shutil.copy(root/"build/probe.jar",client/"mods/probe.jar")
shutil.copy(src/"eula.txt",server)
(server/"server.properties").write_text("server-ip=127.0.0.1\nserver-port=25893\nonline-mode=false\nenforce-secure-profile=false\nlevel-type=minecraft:normal\nlevel-seed=1\nspawn-protection=0\ndifficulty=peaceful\nview-distance=8\nsimulation-distance=6\n")
with (server/"console.txt").open("w") as log:
    s=subprocess.Popen([java,"-Xmx2G","-jar",src/".fabric/server/1.21.1-server.jar","nogui"],cwd=server,stdin=subprocess.PIPE,stdout=log,stderr=subprocess.STDOUT)
    try:
        for _ in range(120):
            if s.poll()!=None: raise RuntimeError("server exited")
            if "Done (" in (server/"console.txt").read_text(errors="replace"): break
            time.sleep(1)
        else: raise TimeoutError("server")
        with (client/"console.txt").open("w") as out:
            run=subprocess.run([java,"-Xmx3G","-Dsteve.demo=true",r"-Dsteve.ffmpeg=C:\Users\User\AppData\Roaming\Python\Python314\site-packages\imageio_ffmpeg\binaries\ffmpeg-win-x86_64-v9.0.2.exe","@classpath",loader["mainClass"],"--version","1.21.1","--gameDir",client,"--assetsDir",install/"assets","--assetIndex",game["assetIndex"]["id"],"--username","Steve","--accessToken","0","--uuid","00000000000000000000000000000001","--width","1280","--height","720","--quickPlayMultiplayer","127.0.0.1:25893"],cwd=client,stdout=out,stderr=subprocess.STDOUT,timeout=470)
        print("Client exit",run.returncode)
        assert "DEMO COMPLETE" in (client/"console.txt").read_text(errors="replace")
    finally:
        if s.poll()==None:
            s.communicate(b"stop\n",timeout=40)




