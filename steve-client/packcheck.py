from pathlib import Path
import shutil,subprocess
root=Path(__file__).resolve().parent
src=root.parent/"Steve Game"
out=root/"build/packcheck"
out.mkdir(exist_ok=True)
for folder in ["mods","config","defaultconfigs","global_packs","scripts","resourcepacks","fancymenu_data","moonlight-global-datapacks"]:
    shutil.copytree(src/folder,out/folder,dirs_exist_ok=True)
shutil.copy(src/"options.txt",out)
shutil.copy(root/"build/probe.jar",out/"mods")
java=Path.home()/"curseforge/minecraft/Install/runtime/java-runtime-delta/windows-x64/java-runtime-delta/bin/java.exe"
assets=Path.home()/"curseforge/minecraft/Install/assets"
with (out/"console.txt").open("w") as log:
    proc=subprocess.run([java,"-Xmx6G","-Dsteve.titleTest=true","@../smoke/client/classpath","net.fabricmc.loader.impl.launch.knot.KnotClient","--version","1.21.1","--gameDir",out,"--assetsDir",assets,"--assetIndex","17","--username","SteveProbe","--accessToken","0","--uuid","00000000000000000000000000000001","--width","720","--height","440"],cwd=out,stdout=log,stderr=subprocess.STDOUT,timeout=210)
print(proc.returncode)
assert "STEVE PACK TITLE PASS" in (out/"console.txt").read_text(errors="replace")

