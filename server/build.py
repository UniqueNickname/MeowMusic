"""Build the integrated Linux server or prepare an upstream reference release."""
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
TREE = "d0f985d9b60e0fb8e4ba0fd87f9bb57ca7d83451"
REPO = "https://github.com/navidrome/navidrome"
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


def prepare_source(out):
    repo = ROOT.parent
    tree = subprocess.check_output(["git", "rev-parse", "HEAD:server/navidrome"],
                                   cwd=repo, text=True).strip()
    if tree != TREE:
        raise SystemExit(f"Unexpected Navidrome tree {tree} for {REV}")
    subprocess.run(["git", "diff", "--exit-code", "--quiet", "HEAD", "--", "server/navidrome"],
                   cwd=repo, check=True)
    # Export only tracked files, preserving executable bits and fixture symlinks.
    subprocess.run(["git", "-c", "core.autocrlf=false", "checkout-index", "--all",
                    f"--prefix={out.as_posix()}/"], cwd=ROOT / "navidrome", check=True)
    workspace = out / "server"
    src = workspace / "navidrome"
    shutil.copyfile(ROOT / "go.work", workspace / "go.work")
    shutil.copytree(ROOT / "meowmusic", workspace / "meowmusic", symlinks=True)
    subprocess.run(["git", "apply", f"--directory={src.relative_to(repo).as_posix()}",
                    "server/meowmusic/mount.patch"], cwd=repo, check=True)
    shutil.copyfile(ROOT / "meowmusic/adapter.go.in", src / "cmd/meowmusic.go")
    return src


def source(out):
    src = prepare_source(out)
    env = dict(os.environ, CGO_ENABLED="1", GOTOOLCHAIN="go1.27.5",
               GOFLAGS="-trimpath -buildvcs=false -mod=readonly", GOWORK=str(src.parent / "go.work"))
    subprocess.run(["npm", "ci", "--no-audit", "--no-fund"], cwd=src / "ui", check=True, env=env)
    subprocess.run(["make", "build", f"GIT_TAG=v{VERSION}-meowmusic", f"GIT_SHA={REV[:8]}"],
                   cwd=src, check=True, env=env)
    for name in ("navidrome", "LICENSE"):
        shutil.copyfile(src / name, out / name)


def host_target():
    arch = platform.machine().lower().replace("x86_64", "amd64").replace("aarch64", "arm64")
    return f"{platform.system().lower()}_{arch}"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    host = host_target()
    targets = ["windows_amd64", "linux_amd64", "linux_arm64"]
    parser.add_argument("--target", default=host, choices=targets)
    parser.add_argument("--archive", type=Path, help="Local upstream release archive")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--source", action="store_true", help="Native MeowMusic build (default on Linux)")
    mode.add_argument("--release", action="store_true", help="Unmodified Navidrome for comparison")
    mode.add_argument("--check-upstream", action="store_true", help="Verify subtree and integration patch")
    args = parser.parse_args()
    BUILD.mkdir(exist_ok=True)
    if args.check_upstream:
        with tempfile.TemporaryDirectory(dir=BUILD) as tmp:
            prepare_source(Path(tmp))
        print(f"Navidrome {VERSION} ({REV}) and integration patch verified")
        return
    if args.source and (args.target != host or not host.startswith("linux_") or args.archive):
        parser.error("--source requires native Linux and no --archive")
    if args.target not in targets:
        parser.error("Unsupported host, specify --target")
    native = host.startswith("linux_") and args.target == host
    dest = ROOT / "bin" / args.target
    dest.mkdir(parents=True, exist_ok=True)
    exe = "navidrome.exe" if args.target.startswith("windows") else "navidrome"
    with tempfile.TemporaryDirectory(dir=BUILD) as tmp:
        out = Path(tmp)
        if args.source or (native and not args.release and not args.archive):
            source(out)
        else:
            release(args.target, args.archive, out)
        (out / exe).chmod(0o755)
        (out / "LICENSE").replace(dest / "LICENSE")
        (out / exe).replace(dest / exe)
    print(dest / exe)


if __name__ == "__main__":
    main()
