"""Record the hashes of the named, reviewed translations in the manifest.

Unlike `translations.mjs --accept` this leaves the entries of all other pages
alone, so a page that somebody else has not translated yet stays stale.

Usage, from the repository root: accept_pages.py docs/page.md [...]
"""
import hashlib
import json
import sys
from pathlib import Path

MANIFEST = Path("site/translations/manifest.json")


def main(pages):
    if not pages or not MANIFEST.is_file():
        sys.exit(__doc__)
    raw = MANIFEST.read_bytes().decode("utf-8")
    newline = "\r\n" if "\r\n" in raw else "\n"
    manifest = json.loads(raw)
    for page in pages:
        page = page.replace("\\", "/")
        if not Path(page).is_file():
            sys.exit(f"No such page: {page}")
        if not (Path("site/translations/ja") / page).is_file():
            sys.exit(f"No Japanese page: {page}")
        text = Path(page).read_bytes().decode("utf-8").replace("\r\n", "\n")
        digest = hashlib.sha256(text.encode("utf-8")).hexdigest()
        print(f"{'unchanged' if manifest.get(page) == digest else 'accepted'} {page}")
        manifest[page] = digest
    text = json.dumps(manifest, indent=2, ensure_ascii=False) + "\n"
    MANIFEST.write_bytes(text.replace("\n", newline).encode("utf-8"))


if __name__ == "__main__":
    main(sys.argv[1:])
