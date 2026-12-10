"""Builds the mod without a local Minecraft install: downloads Minecraft, its libraries, Fabric Loader and Fabric API, then javac + jar.
Used by GitHub Actions; works on Windows too. Needs JDK 25 (javac/jar on PATH or JAVA_HOME).
Output: build/minecraftmcp-<version>.jar"""
import json, os, shutil, subprocess, sys, urllib.request, zipfile
from pathlib import Path

MC = "26.3"
LOADER = "0.20.1"
FABRIC_API = "0.167.0+26.3"

root = Path(__file__).resolve().parent.parent
cache = root / "build-cache"
build = root / "build"


def get(url, dest):
    dest = Path(dest)
    if not dest.exists():
        dest.parent.mkdir(parents=True, exist_ok=True)
        tmp = dest.with_suffix(dest.suffix + ".part")
        with urllib.request.urlopen(url) as r, open(tmp, "wb") as f:
            shutil.copyfileobj(r, f)
        tmp.replace(dest)
    return dest


def tool(name):
    home = os.environ.get("JAVA_HOME")
    exe = name + (".exe" if os.name == "nt" else "")
    return str(Path(home) / "bin" / exe) if home else name


manifest = json.load(urllib.request.urlopen("https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"))
vurl = next(v["url"] for v in manifest["versions"] if v["id"] == MC)
ver = json.loads(get(vurl, cache / f"{MC}.json").read_text())

cp = [get(ver["downloads"]["client"]["url"], cache / f"minecraft-{MC}-client.jar")]
for lib in ver["libraries"]:
    art = lib.get("downloads", {}).get("artifact")
    if art and "natives" not in lib["name"]:
        cp.append(get(art["url"], cache / "libs" / art["path"]))

fm = "https://maven.fabricmc.net/net/fabricmc"
cp.append(get(f"{fm}/fabric-loader/{LOADER}/fabric-loader-{LOADER}.jar", cache / f"fabric-loader-{LOADER}.jar"))
api = get(f"{fm}/fabric-api/fabric-api/{FABRIC_API}/fabric-api-{FABRIC_API}.jar", cache / f"fabric-api-{FABRIC_API}.jar")

shutil.rmtree(build, ignore_errors=True)
deps, classes = build / "deps", build / "classes"
deps.mkdir(parents=True)
with zipfile.ZipFile(api) as z:  # Fabric API ships its modules as nested jars; javac needs them unpacked
    for n in z.namelist():
        if n.startswith("META-INF/jars/fabric-") and n.endswith(".jar"):
            cp.append(deps / Path(n).name)
            cp[-1].write_bytes(z.read(n))

sources = [str(p) for p in (root / "src/main/java").rglob("*.java")]
args = build / "javac.args"
q = lambda p: '"' + str(p).replace("\\", "/") + '"'
args.write_text("\n".join(["-encoding", "UTF-8", "--release", "25", "-nowarn", "-d", q(classes),
                           "-cp", q(os.pathsep.join(map(str, cp)))] + [q(s) for s in sources]))
subprocess.run([tool("javac"), f"@{args}"], check=True)

version = json.loads((root / "src/main/resources/fabric.mod.json").read_text(encoding="utf-8"))["version"]
out = build / f"minecraftmcp-{version}.jar"
subprocess.run([tool("jar"), "--create", "--file", str(out), "-C", str(classes), ".", "-C", str(root / "src/main/resources"), "."], check=True)
print(f"Built {out}")
if os.environ.get("GITHUB_OUTPUT"):
    with open(os.environ["GITHUB_OUTPUT"], "a") as f:
        f.write(f"jar={out}\nversion={version}\n")
