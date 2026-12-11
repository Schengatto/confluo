#!/usr/bin/env python3
"""Generate Flathub offline cargo-sources.json from linux/Cargo.lock."""

import json
import pathlib
import tomllib

ROOT = pathlib.Path(__file__).resolve().parents[2]
LOCK_PATH = ROOT / "Cargo.lock"
OUT_PATH = pathlib.Path(__file__).resolve().parent / "cargo-sources.json"


def main() -> None:
    lock = tomllib.loads(LOCK_PATH.read_text(encoding="utf-8"))
    sources = []

    for pkg in lock.get("package", []):
        src = pkg.get("source", "")
        if not src.startswith("registry+https://github.com/rust-lang/crates.io-index"):
            continue
        name = pkg["name"]
        version = pkg["version"]
        checksum = pkg.get("checksum")
        if not checksum:
            raise RuntimeError(f"Missing checksum for {name} {version}")
        crate_dir = f"cargo/vendor/{name}-{version}"
        sources.append(
            {
                "type": "archive",
                "archive-type": "tar-gzip",
                "url": f"https://static.crates.io/crates/{name}/{name}-{version}.crate",
                "sha256": checksum,
                "dest": crate_dir,
            }
        )
        sources.append(
            {
                "type": "inline",
                "contents": json.dumps({"files": {}, "package": checksum}),
                "dest": crate_dir,
                "dest-filename": ".cargo-checksum.json",
            }
        )

    sources.append(
        {
            "type": "inline",
            "contents": (
                "[source.crates-io]\n"
                'replace-with = "vendored-sources"\n\n'
                "[source.vendored-sources]\n"
                'directory = "cargo/vendor"\n'
            ),
            "dest": "cargo",
            "dest-filename": "config.toml",
        }
    )

    OUT_PATH.write_text(json.dumps(sources, indent=2) + "\n", encoding="utf-8")
    print(f"Wrote {OUT_PATH} ({(len(sources) - 1) // 2} crates)")


if __name__ == "__main__":
    main()
