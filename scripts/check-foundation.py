"""Check that shared guidance and its local links will survive a fresh checkout."""
import json
import os
import re
import subprocess
import sys
from pathlib import Path
from urllib.parse import unquote, urlsplit

ROOT = Path(__file__).resolve().parents[1]
INLINE_LINK = re.compile(r"\]\((?:<([^>]+)>|([^()\s]+))\)")
REFERENCE = re.compile(r"^\s*\[[^]]+\]:\s*<?([^>\s]+)>?")


def main():
    paths = subprocess.check_output(
        ["git", "ls-files", "-z"], cwd=ROOT
    ).split(b"\0")
    tracked = {Path(os.fsdecode(path)) for path in paths if path}
    shipped = tracked | {parent for path in tracked for parent in path.parents}
    errors = []
    required = ["AGENTS.md", "README.md", "future_roadmap.md", ".gemini/settings.json"]
    for name in required:
        if Path(name) not in tracked or not (ROOT / name).is_file():
            errors.append(f"{name}: missing from checkout or index")

    settings_path = ROOT / ".gemini/settings.json"
    if settings_path.is_file():
        try:
            settings = json.loads(settings_path.read_text(encoding="utf-8"))
            if settings["context"]["fileName"] != "AGENTS.md":
                errors.append("Gemini project context must select the shared AGENTS.md")
        except (ValueError, TypeError, KeyError) as error:
            errors.append(f"Invalid Gemini project settings: {error}")

    skills = sorted((ROOT / ".agents/skills").glob("*/SKILL.md"))
    if not skills:
        errors.append("No repository skills found")
    for skill in skills:
        content = skill.read_text(encoding="utf-8")
        header = re.match(r"\A---\n(.*?)\n---(?:\n|$)", content, re.S)
        fields = dict(re.findall(r"^(name|description):\s*(.+)$", header[1], re.M)) if header else {}
        if fields.get("name") != skill.parent.name or not fields.get("description", "").strip():
            errors.append(f"{skill.relative_to(ROOT)}: invalid name or missing description")
        if skill.relative_to(ROOT) not in tracked:
            errors.append(f"{skill.relative_to(ROOT)}: skill missing from index")

    documents = sorted(path for path in tracked if path.suffix.lower() == ".md")
    for path in documents:
        file = ROOT / path
        if not file.is_file():
            errors.append(f"{path}: tracked document missing from checkout")
            continue
        fence = None
        for number, line in enumerate(file.read_text(encoding="utf-8-sig").splitlines(), 1):
            marker = re.match(r"^\s*(" + chr(96) + r"{3,}|~{3,})", line)
            if marker:
                if fence is None:
                    fence = marker[1]
                elif marker[1].startswith(fence):
                    fence = None
                continue
            if fence:
                continue
            reference = REFERENCE.match(line)
            targets = [reference[1]] if reference else []
            targets.extend(a or b for a, b in INLINE_LINK.findall(line))
            for target in targets:
                url = urlsplit(target)
                if url.scheme or url.netloc or not url.path:
                    continue
                resolved = (file.parent / unquote(url.path)).resolve()
                if not resolved.is_relative_to(ROOT) or resolved.relative_to(ROOT) not in shipped or not resolved.exists():
                    errors.append(f"{path}:{number}: target unavailable in a fresh checkout: {target}")

    if errors:
        print("\n".join(errors), file=sys.stderr)
        return 1
    print(f"Verified {len(documents)} tracked Markdown files, their local file links, "
          f"{len(skills)} shared skills and Gemini's context filename.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
