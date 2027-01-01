"""Start the local server with isolated data, cache and music directories."""
import argparse
import os
import subprocess
from pathlib import Path

from build import ROOT, host_target


def command(state, music, port):
    binary = ROOT / "bin" / host_target() / ("navidrome.exe" if os.name == "nt" else "navidrome")
    if not binary.is_file():
        raise SystemExit("Run build.py first for this host")
    if not 1 <= port <= 65535:
        raise SystemExit("Invalid port")
    if music is None:
        music = state / "music"
        music.mkdir(mode=0o700, parents=True, exist_ok=True)
    if not music.is_dir():
        raise SystemExit(f"Music directory not found: {music}")
    data, cache = state / "data", state / "cache"
    for folder in (data, cache):
        if folder in music.parents or music in folder.parents or folder == music:
            raise SystemExit("Music must be separate from data and cache")
        folder.mkdir(mode=0o700, parents=True, exist_ok=True)
    env = {k: v for k, v in os.environ.items() if not k.upper().startswith("ND_")}
    env.update(ND_DATAFOLDER=str(data), ND_CACHEFOLDER=str(cache),
               ND_MUSICFOLDER=str(music), ND_PORT=str(port))
    return [str(binary), "--configfile", str(ROOT / "navidrome.toml")], env


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--state", type=Path, default=ROOT / "var")
    parser.add_argument("--music", type=Path)
    parser.add_argument("--port", type=int, default=4533)
    args = parser.parse_args()
    state = args.state.resolve()
    cmd, env = command(state, args.music.resolve() if args.music else None, args.port)
    os.chdir(state)
    if os.name == "nt":
        # Windows execve returns the console to the shell before Navidrome exits.
        with subprocess.Popen(cmd, env=env) as server:
            try:
                raise SystemExit(server.wait())
            except KeyboardInterrupt:
                # The child receives the same console Ctrl+C.
                raise SystemExit(server.wait())
    os.execve(cmd[0], cmd, env)
