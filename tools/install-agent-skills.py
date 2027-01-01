#!/usr/bin/env python3
"""Install selected project-scoped Agent Skills from the pinned manifest."""
import argparse
import json
from pathlib import Path, PurePosixPath
import re
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
SKILLS = ROOT / ".agents" / "skills"
MANIFEST = ROOT / ".agents" / "skills.lock.json"
MARKER = ".meowmusic-source.json"


def git(directory, *args):
    return subprocess.check_output(
        ["git", "-C", str(directory), *args], text=True
    ).strip()


def load_manifest():
    data = json.loads(MANIFEST.read_text(encoding="utf-8"))
    if data["schema_version"] != 1:
        raise ValueError("Unsupported skill manifest version")
    names = set()
    for source in data["sources"]:
        if not re.fullmatch(r"[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+", source["repository"]):
            raise ValueError("Invalid upstream repository")
        if not re.fullmatch(r"[0-9a-f]{40}", source["revision"]):
            raise ValueError("Upstream must be pinned to a full commit SHA")
        for skill in source["skills"]:
            name = skill["name"]
            path = PurePosixPath(skill["path"])
            if (not re.fullmatch(r"[a-z0-9-]+", name) or name in names
                    or path.is_absolute() or ".." in path.parts
                    or path.name != name):
                raise ValueError(f"Invalid or duplicate skill: {name}")
            names.add(name)
    return data["sources"]


def identity(source, skill):
    return {"repository": source["repository"], "revision": source["revision"],
            "path": skill["path"]}


def installed(source, skill):
    dest = SKILLS / skill["name"]
    marker = dest / MARKER
    if not dest.exists():
        return False
    if not marker.is_file():
        raise ValueError(f"{dest} already exists and is not installer-managed")
    if json.loads(marker.read_text(encoding="utf-8")) != identity(source, skill):
        raise ValueError(f"{dest} uses a different revision; remove the managed copy before reinstalling")
    if not (dest / "SKILL.md").is_file():
        raise ValueError(f"{dest} is incomplete; remove it before reinstalling")
    return True


def checkout(source, selected, checkout_dir):
    git(checkout_dir, "init", "--quiet")
    git(checkout_dir, "remote", "add", "origin",
        f"https://github.com/{source['repository']}.git")
    git(checkout_dir, "fetch", "--quiet", "--depth=1", "--filter=blob:none",
        "origin", source["revision"])
    git(checkout_dir, "sparse-checkout", "set", "--cone",
        *(skill["path"] for skill in selected))
    git(checkout_dir, "checkout", "--quiet", "--detach", source["revision"])
    if git(checkout_dir, "rev-parse", "HEAD") != source["revision"]:
        raise ValueError("Fetched revision did not match the manifest")


def copy_skill(source, skill, checkout_dir):
    origin = checkout_dir / skill["path"]
    instructions = origin / "SKILL.md"
    if not instructions.is_file():
        raise ValueError(f"Missing upstream skill: {skill['path']}")
    if not re.search(r"^name:\s*" + re.escape(skill["name"]) + r"\s*$",
                     instructions.read_text(encoding="utf-8"), re.MULTILINE):
        raise ValueError(f"Unexpected upstream skill name: {skill['name']}")
    if any(p.is_symlink() for p in origin.rglob("*")):
        raise ValueError(f"Unexpected symlink in skill: {skill['name']}")

    # Stage beside the final destination; never overwrite existing project skills.
    with tempfile.TemporaryDirectory(prefix=".install-", dir=SKILLS) as temporary:
        staged = Path(temporary) / skill["name"]
        shutil.copytree(origin, staged)
        for notice in checkout_dir.iterdir():
            if notice.is_file() and notice.name.upper().startswith(("LICENSE", "COPYING", "NOTICE")):
                licenses = staged / ".upstream-notices"
                licenses.mkdir(exist_ok=True)
                shutil.copy2(notice, licenses / notice.name)
        (staged / MARKER).write_text(
            json.dumps(identity(source, skill), indent=2) + "\n", encoding="utf-8")
        destination = SKILLS / skill["name"]
        if destination.exists():
            raise ValueError(f"Refusing to overwrite {destination}")
        staged.rename(destination)


def select(sources, requested):
    groups = {source["group"] for source in sources}
    names = {skill["name"] for source in sources for skill in source["skills"]}
    unknown = set(requested) - groups - names - {"all"}
    if unknown:
        raise ValueError("Unknown group/skill: " + ", ".join(sorted(unknown)))
    return [
        (source, [skill for skill in source["skills"]
                  if "all" in requested or source["group"] in requested
                  or skill["name"] in requested])
        for source in sources
    ]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("selection", nargs="*", help="Skill name(s), group(s), or all")
    parser.add_argument("--list", action="store_true", help="List pinned skill names; no network")
    args = parser.parse_args()
    sources = load_manifest()
    if args.list or not args.selection:
        for source in sources:
            for skill in source["skills"]:
                print(f"{source['group']:<8} {skill['name']:<34} {source['repository']}@{source['revision'][:12]}")
        return
    selected = select(sources, args.selection)
    # Check all collisions before downloading anything.
    pending = [(source, [skill for skill in skills if not installed(source, skill)])
               for source, skills in selected]
    SKILLS.mkdir(parents=True, exist_ok=True)
    for source, skills in pending:
        if not skills:
            continue
        with tempfile.TemporaryDirectory(prefix="meowmusic-skill-source-") as work:
            checkout_dir = Path(work)
            checkout(source, skills, checkout_dir)
            for skill in skills:
                copy_skill(source, skill, checkout_dir)
                print(f"Installed {skill['name']}")
    print("Selected skills are available under .agents/skills/. No global settings changed.")


if __name__ == "__main__":
    try:
        main()
    except (ValueError, OSError, subprocess.CalledProcessError) as error:
        raise SystemExit(f"Skill installation failed: {error}") from None
