"""Set up the selected Ollama model on this Windows PC. Does not change Minecraft files."""
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import time
import urllib.request

MODEL = "qwen3-vl:4b"
BASE = "http://127.0.0.1:11434"
http = urllib.request.build_opener(urllib.request.ProxyHandler({}))

def running():
    try:
        with http.open(BASE + "/api/version", timeout=2) as r:
            return bool(json.load(r).get("version"))
    except (OSError, ValueError):
        return False

def locate():
    path = Path(os.environ["LOCALAPPDATA"]) / "Programs/Ollama/ollama.exe"
    return str(path) if path.is_file() else shutil.which("ollama.exe")

def main():
    exe = locate()
    if not running() and not exe:
        print("Installing Ollama for the current user through Windows Package Manager.")
        winget = shutil.which("winget.exe")
        if not winget:
            sys.exit("Install Ollama from https://ollama.com/download/windows and run this file again.")
        subprocess.run([winget, "install", "--id", "Ollama.Ollama", "--exact",
                        "--source", "winget", "--scope", "user"], check=True)
        exe = locate()
    if not running() and exe:
        env = dict(os.environ, OLLAMA_HOST="127.0.0.1:11434", OLLAMA_NUM_PARALLEL="1", OLLAMA_MAX_LOADED_MODELS="1")
        subprocess.Popen([exe,"serve"],env=env,creationflags=subprocess.CREATE_NO_WINDOW,
                         stdout=subprocess.DEVNULL,stderr=subprocess.STDOUT)
    for _ in range(45):
        if running():
            break
        time.sleep(1)
    else:
        sys.exit("Ollama did not respond locally. Start it and run setup again.")
    with http.open(BASE + "/api/tags", timeout=5) as response:
        installed = {item["name"] for item in json.load(response)["models"]}
    if MODEL not in installed:
        print("Fetching Qwen3-VL 4B. Allow several GB for this download.")
        data = json.dumps({"model":MODEL,"stream":True}).encode()
        with http.open(urllib.request.Request(BASE+"/api/pull",data,{"Content-Type":"application/json"}),timeout=600) as r:
            status = ""
            for line in r:
                d=json.loads(line)
                if d.get("error"):
                    sys.exit(d["error"])
                status=d.get("status","")
                progress = f" {100*d.get('completed',0)/d['total']:.0f}%" if d.get("total") else ""
                print("\r"+(status+progress).ljust(72),end="",flush=True)
            if status!="success":
                sys.exit("The model download was interrupted. Rerun setup to resume.")
    print("\nTesting local generation...")
    messages=[{"role":"user","content":"Say hello in one short sentence."},
              {"role":"assistant","content":"<think>\n\n</think>\n\n"}]
    body={"model":MODEL,"think":False,"stream":False,"messages":messages,
          "options":{"num_ctx":4096,"num_predict":256}}
    with http.open(urllib.request.Request(BASE+"/api/chat",json.dumps(body).encode(),
                   {"Content-Type":"application/json"}),timeout=150) as r:
        if not json.load(r).get("message",{}).get("content","").strip():
            sys.exit("No response from Qwen. Check Ollama.")
    print("Qwen replied. The live client retries automatically every 30 seconds.")
    print("Viewer: http://127.0.0.1:18485/")

if __name__=="__main__":
    try:
        main()
    except (OSError,subprocess.CalledProcessError,ValueError) as error:
        sys.exit(str(error))
