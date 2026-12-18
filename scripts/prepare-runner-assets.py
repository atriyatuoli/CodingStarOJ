from __future__ import annotations

import argparse
import hashlib
import io
import json
from pathlib import Path
import re
import socket
import ssl
import tarfile
import time
from urllib import error
import urllib.request


ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "back-end" / "CodingStarOJ" / "judge-runner" / "assets"
APKS = ASSETS / "apks"
ALPINE_VERSION = "v3.23"
ARCH = "x86_64"
USER_AGENT = "CodingStarOJ-offline-runner-builder/1.0"
SSL_CONTEXT = ssl.create_default_context()
DOWNLOAD_ATTEMPTS = 5
REQUIRED_PACKAGES = ("bash", "g++", "coreutils", "time", "libssl3")


def request_json(url: str) -> object:
    return json.loads(request_bytes(url, timeout=120).decode("utf-8"))


def request_bytes(url: str, timeout: int) -> bytes:
    last_error: Exception | None = None
    for attempt in range(1, DOWNLOAD_ATTEMPTS + 1):
        request = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
        try:
            with urllib.request.urlopen(
                request,
                context=SSL_CONTEXT,
                timeout=timeout,
            ) as response:
                return response.read()
        except (error.URLError, TimeoutError, socket.timeout, ConnectionError) as exc:
            last_error = exc
            if attempt == DOWNLOAD_ATTEMPTS:
                break
            delay = min(2 ** (attempt - 1), 8)
            print(f"Request failed, retrying in {delay}s: {url}")
            time.sleep(delay)
    raise RuntimeError(f"Failed to download {url}") from last_error


def download(url: str, target: Path, expected_sha256: str | None = None) -> None:
    if target.exists() and (expected_sha256 is None or sha256(target) == expected_sha256):
        print(f"Using cached {target.name}")
        return
    target.parent.mkdir(parents=True, exist_ok=True)
    temporary = target.with_suffix(target.suffix + ".part")
    last_error: Exception | None = None
    for attempt in range(1, DOWNLOAD_ATTEMPTS + 1):
        request = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
        try:
            print(f"Downloading {target.name} ({attempt}/{DOWNLOAD_ATTEMPTS})")
            temporary.unlink(missing_ok=True)
            with urllib.request.urlopen(
                request,
                context=SSL_CONTEXT,
                timeout=300,
            ) as response:
                with temporary.open("wb") as output:
                    while chunk := response.read(1024 * 1024):
                        output.write(chunk)
            if expected_sha256 is not None and sha256(temporary) != expected_sha256:
                raise RuntimeError(f"Checksum mismatch for {target.name}")
            temporary.replace(target)
            return
        except (error.URLError, TimeoutError, socket.timeout, ConnectionError, RuntimeError) as exc:
            last_error = exc
            temporary.unlink(missing_ok=True)
            if attempt == DOWNLOAD_ATTEMPTS:
                break
            delay = min(2 ** (attempt - 1), 8)
            print(f"Download failed, retrying in {delay}s: {target.name}")
            time.sleep(delay)
    raise RuntimeError(f"Failed to download {target.name}") from last_error


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as source:
        while chunk := source.read(1024 * 1024):
            digest.update(chunk)
    return digest.hexdigest()


def prepare_jdk() -> None:
    assets = request_json(
        "https://api.adoptium.net/v3/assets/latest/21/hotspot"
        "?architecture=x64&image_type=jdk&os=alpine-linux&vendor=eclipse"
    )
    package = assets[0]["binary"]["package"]
    download(package["link"], ASSETS / "jdk21.tar.gz", package["checksum"])


def read_apk_index(repository: str) -> list[dict[str, str]]:
    url = (
        f"https://dl-cdn.alpinelinux.org/alpine/{ALPINE_VERSION}/"
        f"{repository}/{ARCH}/APKINDEX.tar.gz"
    )
    compressed = request_bytes(url, timeout=120)
    with tarfile.open(fileobj=io.BytesIO(compressed), mode="r:gz") as archive:
        index_text = archive.extractfile("APKINDEX").read().decode("utf-8")

    packages: list[dict[str, str]] = []
    for block in index_text.split("\n\n"):
        fields: dict[str, str] = {}
        for line in block.splitlines():
            if len(line) >= 2 and line[1] == ":":
                fields[line[0]] = line[2:]
        if "P" in fields and "V" in fields:
            fields["repository"] = repository
            packages.append(fields)
    return packages


def dependency_name(value: str) -> str:
    return re.split(r"[<>=~]", value, maxsplit=1)[0]


def prepare_apks() -> None:
    packages = read_apk_index("main") + read_apk_index("community")
    by_name = {package["P"]: package for package in packages}
    providers: dict[str, dict[str, str]] = {}
    for package in packages:
        providers.setdefault(package["P"], package)
        for provided in package.get("p", "").split():
            providers.setdefault(dependency_name(provided), package)

    selected: dict[str, dict[str, str]] = {}
    pending = list(REQUIRED_PACKAGES)
    while pending:
        dependency = dependency_name(pending.pop())
        if not dependency or dependency.startswith("!"):
            continue
        package = by_name.get(dependency) or providers.get(dependency)
        if package is None:
            if dependency.startswith(("so:", "cmd:", "pc:")):
                raise RuntimeError(f"No Alpine package provides {dependency}")
            raise RuntimeError(f"No Alpine package found for dependency {dependency}")
        name = package["P"]
        if name in selected:
            continue
        selected[name] = package
        pending.extend(package.get("D", "").split())

    APKS.mkdir(parents=True, exist_ok=True)
    expected_files: set[str] = set()
    for package in sorted(selected.values(), key=lambda item: item["P"]):
        filename = f"{package['P']}-{package['V']}.apk"
        expected_files.add(filename)
        url = (
            f"https://dl-cdn.alpinelinux.org/alpine/{ALPINE_VERSION}/"
            f"{package['repository']}/{ARCH}/{filename}"
        )
        download(url, APKS / filename)

    for existing in APKS.glob("*.apk"):
        if existing.name not in expected_files:
            existing.unlink()
    print(
        f"Prepared {len(expected_files)} Alpine packages for "
        f"{', '.join(REQUIRED_PACKAGES)}"
    )


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--python-only", action="store_true", help="Reuse an existing judge toolchain image")
    arguments = parser.parse_args()
    ASSETS.mkdir(parents=True, exist_ok=True)
    if not arguments.python_only:
        prepare_jdk()
        prepare_apks()
    manifest = ASSETS.parent / "python-apks.sha256"
    for line in manifest.read_text(encoding="ascii").splitlines():
        checksum, filename = line.split()
        url = f"https://dl-cdn.alpinelinux.org/alpine/{ALPINE_VERSION}/main/{ARCH}/{filename}"
        download(url, ASSETS / "python-apks" / filename, checksum)
    print(f"Runner assets are ready in {ASSETS}")


if __name__ == "__main__":
    main()
