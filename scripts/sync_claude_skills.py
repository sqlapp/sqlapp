"""Check or refresh the Claude Code copies of the repository skills.

`.agents/skills/` is the source, read directly by Codex and Antigravity. Claude Code reads
only `.claude/skills/`. Run without arguments to check, or with `--write` to refresh.
"""
from pathlib import Path
import sys

SOURCE = ".agents/skills"
COPY = ".claude/skills"


def skill_files(root):
    """Return the files by relative path, without the Codex-only `<skill>/agents/` folder."""
    files = {}
    for path in sorted(root.rglob("*")):
        relative = path.relative_to(root)
        if not path.is_file() or "__pycache__" in relative.parts or relative.parts[1:2] == ("agents",):
            continue
        files[relative.as_posix()] = path
    return files


def content(path):
    # A checkout can have CRLF or LF; only a difference in the text matters.
    return path.read_bytes().replace(b"\r\n", b"\n")


def synchronize(repository, write=False):
    """Return (differences, unknown skills). With write, resolve the differences."""
    source_root, copy_root = repository / SOURCE, repository / COPY
    source, copy = skill_files(source_root), skill_files(copy_root)
    if not source:
        raise SystemExit(f"No skills found in {source_root}")
    skills = {name.split("/")[0] for name in source}
    differences = []
    for name, path in source.items():
        if name in copy and content(copy[name]) == content(path):
            continue
        differences.append(f"{'changed' if name in copy else 'missing'}: {COPY}/{name}")
        if write:
            target = copy_root / name
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(path.read_bytes())
    unknown = set()
    for name, path in copy.items():
        skill = name.split("/")[0]
        if skill not in skills:
            unknown.add(skill)
        elif name not in source:
            differences.append(f"obsolete: {COPY}/{name}")
            if write:
                path.unlink()
    return differences, sorted(unknown)


def main(arguments):
    if arguments not in ([], ["--write"]):
        raise SystemExit("Usage: python scripts/sync_claude_skills.py [--write]")
    write = bool(arguments)
    differences, unknown = synchronize(Path(__file__).resolve().parent.parent, write)
    for difference in differences:
        print(("updated " if write else "") + difference)
    for skill in unknown:
        # Never deleted automatically: it may be a new skill created in the wrong folder.
        print(f"no source: {COPY}/{skill} (move it to {SOURCE}/ or delete it)")
    if differences and not write:
        print("Edit the source, then run: python scripts/sync_claude_skills.py --write")
    if unknown or (differences and not write):
        return 1
    print("Claude Code skills match the source.")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
