"""Build a private, exact instruction list from an opt-in AniTTS JSON export."""

import argparse
import json
import os
from pathlib import Path
import subprocess
import sys


ROOT = Path(__file__).resolve().parents[1]


def private_path(path):
    """Keep both files out of public checkout paths, including symlink aliases."""
    path = path.resolve()
    checkout = next((folder for folder in path.parents if (folder / ".git").exists()), None)
    if checkout is not None and checkout != ROOT:
        raise ValueError
    if path.is_relative_to(ROOT):
        if not path.is_relative_to(ROOT / ".work"):
            raise ValueError
        ignored = subprocess.run(
            ["git", "-C", str(ROOT), "check-ignore", "-q", "--", str(path.relative_to(ROOT))],
            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
        )
        if ignored.returncode != 0:
            raise ValueError
    return path


def extract(rows, caller, language, minimum, misses_only):
    if minimum < 1 or not isinstance(rows, list) or not all(isinstance(row, dict) for row in rows):
        raise ValueError
    selected = [row for row in rows if row.get("caller") == caller and row.get("language") == language]
    counts = {}
    summary = dict(matched=len(selected), redacted=0, cancelled=0, failed=0, completed=0, hits=0)
    if not all(type(row.get("time")) is int for row in selected):
        raise ValueError
    for row in sorted(selected, key=lambda item: item["time"]):
        if (type(row.get("hit")) is not bool or type(row.get("cancelled")) is not bool
                or not isinstance(row.get("error"), str) or type(row.get("firstMs")) is not int):
            raise ValueError
        if row["cancelled"]:
            summary["cancelled"] += 1
        elif row["error"] or row["firstMs"] < 0:
            summary["failed"] += 1
        else:
            summary["completed"] += 1
            summary["hits"] += int(row["hit"])
        text = row.get("text")
        if text is None:
            summary["redacted"] += 1
            continue
        if misses_only and row["hit"]:
            continue
        if (not isinstance(text, str) or not text.strip() or text.startswith("\ufeff")
                or any(c in text for c in "\r\n\x00") or len(text.encode("utf-16-le")) > 8000):
            raise ValueError
        counts[text] = counts.get(text, 0) + 1
    lines = [text for text, count in counts.items() if count >= minimum]
    output = "\n".join(lines)
    # Match the app's one-instruction-per-line import limits in UTF-16 code units.
    if len(lines) > 300 or len(output.encode("utf-16-le")) > 65536:
        raise ValueError
    return output, dict(summary, unique_written=len(lines))


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("export", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--caller", default="com.here.app.maps")
    parser.add_argument("--language", default="ja-JP")
    parser.add_argument("--minimum", type=int, default=1, help="Minimum number of occurrences")
    parser.add_argument("--misses-only", action="store_true", help="Select rows with hit=false")
    args = parser.parse_args(argv)
    try:
        source = private_path(args.export)
        if args.output.is_symlink() or args.output.suffix.lower() != ".txt":
            raise ValueError
        target = private_path(args.output)
        if not source.is_file() or source.stat().st_size > 16 * 1024 * 1024:
            raise ValueError
        rows = json.loads(source.read_text(encoding="utf-8-sig"))
        output, summary = extract(rows, args.caller, args.language, args.minimum, args.misses_only)
        if output:
            with open(target, "xb", opener=lambda path, flags: os.open(path, flags, 0o600)) as stream:
                stream.write(output.encode("utf-8"))
    except FileExistsError:
        print("Choose a new private .txt file. Overwriting is disabled.", file=sys.stderr)
        return 2
    except (OSError, ValueError, RuntimeError):
        print("Check private paths, export format and exact instruction import limits.", file=sys.stderr)
        return 2
    print(json.dumps(summary))
    if not output:
        print("No matching detailed text. No file written.", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
