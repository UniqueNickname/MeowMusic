"""Prepare the pinned Navidrome server. Requires Python 3.10+."""
import argparse
import hashlib
import os
import platform
import shutil
import subprocess
import tarfile
import tempfile
import urllib.request
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent
BUILD = ROOT / ".build"
VERSION = "0.66.0"
REV = "759695ae53a36c004b48eb7ba3ddc2b87765c092"
REPO = "https://github.com/navidrome/navidrome"
# Extracted executable from navidrome_0.66.0_aarch64.deb in termux-main.
TERMUX_SHA256 = "b11deaf3fc02f98545ffd707a1bc5427dbe97a296067ffac37aae8477c57517c"
SHA256 = {
    "windows_amd64.zip": "22da7e2d9592b0e3133110b481f9906ee0d6284c739cd896e9d70e3d8784d088",
    "linux_arm64.tar.gz": "d22225d6ecc7d2783cb00c827d8d4a302b71602beb8df1209b2339ad3f18905e",
    "linux_amd64.tar.gz": "97e01f314a3539e3a9d6d5872180a41a51aa1de027aa9ba336fb7bedd0a9d916",
}


def release(target, archive, out):
    suffix = target + (".zip" if target.startswith("windows") else ".tar.gz")
    name = f"navidrome_{VERSION}_{suffix}"
    downloaded = False
    if not archive:
        archive = BUILD / name
        if not archive.exists():
            url = f"{REPO}/releases/download/v{VERSION}/{name}"
            with urllib.request.urlopen(url, timeout=120) as response:
                with (out / name).open("wb") as stream:
                    shutil.copyfileobj(response, stream)
            archive = out / name
            downloaded = True
    if hashlib.sha256(archive.read_bytes()).hexdigest() != SHA256[suffix]:
        raise SystemExit(f"SHA256 mismatch: {archive}")
    if downloaded:
        archive = archive.replace(BUILD / name)
    if suffix.endswith(".zip"):
        with zipfile.ZipFile(archive) as bundle:
            for name in ("navidrome.exe", "LICENSE"):
                (out / name).write_bytes(bundle.read(name))
    else:
        with tarfile.open(archive, "r:gz") as bundle:
            for name in ("navidrome", "LICENSE"):
                with bundle.extractfile(name) as stream:
                    (out / name).write_bytes(stream.read())


def source(checkout, out):
    src = out / "src"
    subprocess.run(["git", "-c", "core.autocrlf=false", "clone", "--depth=1",
                    "--branch", f"v{VERSION}", str(checkout or REPO), src], check=True)
    head = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=src, text=True)
    if head.strip() != REV:
        raise SystemExit("Unexpected upstream revision")
    env = dict(os.environ, CGO_ENABLED="1", GOTOOLCHAIN="go1.27.5",
               GOFLAGS="-trimpath -buildvcs=false -mod=readonly", GOWORK="off")
    subprocess.run(["npm", "ci", "--no-audit", "--no-fund"], cwd=src / "ui", check=True, env=env)
    subprocess.run(["make", "build", f"GIT_TAG=v{VERSION}", f"GIT_SHA={REV[:8]}"],
                   cwd=src, check=True, env=env)
    for name in ("navidrome", "LICENSE"):
        shutil.copyfile(src / name, out / name)


def host_target():
    arch = platform.machine().lower().replace("x86_64", "amd64").replace("aarch64", "arm64")
    if "TERMUX_VERSION" in os.environ or os.environ.get("PREFIX", "").endswith("/com.termux/files/usr"):
        return f"termux_{arch}"
    return f"{platform.system().lower()}_{arch}"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    host = host_target()
    targets = ["windows_amd64", "linux_amd64", "linux_arm64", "termux_arm64"]
    parser.add_argument("--target", default=host, choices=targets)
    parser.add_argument("--archive", type=Path, help="Local upstream release archive")
    parser.add_argument("--source", action="store_true", help="Native Linux build with upstream Makefile")
    parser.add_argument("--checkout", type=Path, help="Local Git mirror for --source")
    args = parser.parse_args()
    if args.source and (args.target != host or not host.startswith("linux_") or args.archive):
        parser.error("--source requires native Linux and no --archive")
    if args.checkout and not args.source:
        parser.error("--checkout requires --source")
    if args.target not in targets:
        parser.error("Unsupported host, specify --target")
    if args.target == "termux_arm64" and args.archive:
        parser.error("Use pkg install navidrome=0.66.0 on Termux")
    BUILD.mkdir(exist_ok=True)
    dest = ROOT / "bin" / args.target
    dest.mkdir(parents=True, exist_ok=True)
    exe = "navidrome.exe" if args.target.startswith("windows") else "navidrome"
    with tempfile.TemporaryDirectory(dir=BUILD) as tmp:
        out = Path(tmp)
        if args.target == "termux_arm64":
            binary = Path(os.environ.get("PREFIX", "/data/data/com.termux/files/usr")) / "bin/navidrome"
            if not binary.is_file() or hashlib.sha256(binary.read_bytes()).hexdigest() != TERMUX_SHA256:
                raise SystemExit("Install the pinned Termux aarch64 package: pkg install navidrome=0.66.0")
            shutil.copyfile(binary, out / exe)
        elif args.source:
            source(args.checkout, out)
        else:
            release(args.target, args.archive, out)
        (out / exe).chmod(0o755)
        if (out / "LICENSE").exists():
            (out / "LICENSE").replace(dest / "LICENSE")
        (out / exe).replace(dest / exe)
    print(dest / exe)


if __name__ == "__main__":
    main()
