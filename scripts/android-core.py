"""Stage the pinned Android build of Codex. Never execute package scripts."""
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tarfile
import uuid

ROOT = Path(__file__).resolve().parents[1]
LOCK = json.loads((ROOT / "android/codex-runtime.json").read_text(encoding="utf-8"))
FILES = {
    "codex": {"bin/codex": "libcodex.so"},
    "openssl": {"lib/libssl.so.4": "libslssl.so", "lib/libcrypto.so.4": "libslcrypto.so"},
}
PREFIX = "./data/data/com.termux/files/usr/"


def check_hash(path, expected):
    with path.open("rb") as source:
        digest = hashlib.file_digest(source, "sha256").hexdigest()
    if digest != expected:
        raise ValueError(f"Digest mismatch: {path}")


def archive(cache, relative, digest):
    # Windows does not accept the colon in OpenSSL's Debian epoch.
    path = cache / (digest + ".deb")
    if not path.exists():
        cache.mkdir(parents=True, exist_ok=True)
        pending = cache / (digest + "." + uuid.uuid4().hex + ".part")
        subprocess.run(["curl.exe", "--proto", "=https", "--proto-redir", "=https",
                        "-fsSL", "--retry", "2", "--max-time", "600",
                        LOCK["source"] + relative, "--output", str(pending)], check=True)
        check_hash(pending, digest)
        if not path.exists():
            pending.rename(path)
    check_hash(path, digest)
    return path


def relocate(data, name):
    # Only the pinned .dynstr strings change. Keep file offsets, machine code,
    # PT_LOAD alignment and version references intact. Do not load libraries
    # from another Android package. Verify the entire resulting binary below.
    if data[:6] != b"\x7fELF\x02\x01":
        raise ValueError("Expected little-endian ELF64")
    pairs = [(b"libcrypto.so.4", b"libslcrypto.so"),
             (b"/data/data/com.termux/files/usr/lib", b"$ORIGIN")]
    if name != "libslcrypto.so":
        pairs.append((b"libssl.so.4", b"libslssl.so"))
    for old, new in pairs:
        pos = data.index(old + b"\0", 0, 1024 * 1024)
        data[pos:pos + len(old)] = new.ljust(len(old), b"\0")


def extract(path, names, hashes, dest):
    wanted = {PREFIX + rel: name for rel, name in names.items()}
    with path.open("rb") as raw:
        if raw.read(8) != b"!<arch>\n":
            raise ValueError("Invalid deb")
        while True:
            header = raw.read(60)
            if len(header) != 60 or header[58:] != b"\x60\n":
                raise ValueError("Missing data archive")
            length = int(header[48:58])
            if header[:16].rstrip(b" /") == b"data.tar.xz":
                break
            raw.seek(length + length % 2, 1)
        with tarfile.open(fileobj=raw, mode="r|xz", bufsize=512 * 1024) as tar:
            for entry in tar:
                if entry.name not in wanted:
                    continue
                if not entry.isfile() or not 0 < entry.size <= 350_000_000:
                    raise ValueError("Unexpected ELF member")
                name = wanted.pop(entry.name)
                data = bytearray(entry.size)
                with tar.extractfile(entry) as stream:
                    if stream.readinto(data) != entry.size:
                        raise ValueError("Truncated binary")
                relocate(data, name)
                if hashlib.sha256(data).hexdigest() != hashes[name]:
                    raise ValueError(f"Unexpected relocated {name}")
                (dest / name).write_bytes(data)
                del data
                if not wanted:
                    return
    raise ValueError(f"Missing {wanted}")


def stage(app, cache):
    for abi, target in LOCK["targets"].items():
        dest = app / "src/main/jniLibs" / abi
        dest.mkdir(parents=True, exist_ok=True)
        for package, names in FILES.items():
            extract(archive(cache, *target[package]), names, target["outputs"], dest)
        print(f"Verified Codex {LOCK['version']} for {abi}")


if __name__ == "__main__":
    app = Path(sys.argv[1]).resolve()
    cache = Path(os.environ.get("SERVERLOOM_ANDROID_CORE_CACHE", str(app.parent.parent / "core-cache")))
    stage(app, cache)
