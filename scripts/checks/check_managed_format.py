"""Check C# whitespace across both checkouts or just the files affected by a PR."""
import argparse
from pathlib import Path
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
PATCHES = ROOT / "external/tML-Pocket-Patches"


def sources(repo):
    paths = subprocess.check_output(
        ["git", "ls-files", "-z", "--cached", "--others", "--exclude-standard", "--", "*.cs", ".editorconfig",
         "*/.editorconfig"], cwd=repo
    )
    for name in paths.decode().split("\0"):
        path = repo / name
        if name and path.is_file():
            yield path


def affected_sources(base):
    paths = subprocess.check_output(
        ["git", "diff", "--no-renames", "--name-only", "-z", base, "HEAD", "--"], cwd=ROOT
    )
    return {Path(name) for name in paths.decode().split("\0") if name}


def needs_format_check(path, changed):
    if changed is None:
        return True
    # A changed submodule revision can affect any patch source. Config changes
    # also affect descendants even when the sources themselves did not change.
    return (path in changed or
            (PATCHES.relative_to(ROOT) in changed and PATCHES.relative_to(ROOT) in path.parents) or
            any(parent / ".editorconfig" in changed for parent in path.parents))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base", help="Compare the checked-out merge commit with this base commit")
    args = parser.parse_args()
    changed = affected_sources(args.base) if args.base else None
    selected = 0
    # A folder scan at the launcher root would include unrelated worktrees and downloaded SDKs.
    with tempfile.TemporaryDirectory(prefix="tml-format-") as directory:
        for repo in (ROOT, PATCHES):
            if not (repo / ".git").exists():
                raise SystemExit(f"Missing Git checkout: {repo}")
            count = 0
            for source in sources(repo):
                relative = source.relative_to(ROOT)
                if source.suffix == ".cs":
                    count += 1
                    if not needs_format_check(relative, changed):
                        continue
                    selected += 1
                target = Path(directory) / relative
                target.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(source, target)
            if not count:
                raise SystemExit(f"No C# files found in {repo}")
        print(f"Checking {selected} C# sources", flush=True)
        if not selected:
            return 0
        result = subprocess.run(["dotnet", "format", "whitespace", directory, "--folder",
                                 "--verify-no-changes", "--verbosity", "quiet"], cwd=ROOT)
        return result.returncode


if __name__ == "__main__":
    raise SystemExit(main())
