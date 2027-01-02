# Spotishit - an open music player framework.
# Copyright (C) 2026 Spotishit contributors. Portions are derived from the
# upstream projects listed in NOTICE.md, whose authors retain their copyright.
#
# This file is part of Spotishit and is distributed under the terms of the
# GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
# the project root. Spotishit is not affiliated with, endorsed by, or
# sponsored by any music streaming service.

"""Packs a Gradle-built APK more tightly, aligns it (-P 16) and signs it."""

from __future__ import annotations

import argparse
import hashlib
import os
import re
import shutil
import struct
import subprocess
import sys
import tempfile
import time
import zipfile
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

SIG_ENTRY_RE = re.compile(r"^META-INF/(?:MANIFEST\.MF|[^/]+\.(?:SF|RSA|DSA|EC))$")
UPDATE_SIGNER = "afd8e5082cd64cd42e6d32b7d3ab639c2cd81111cccd5d70c35a21311050476f"

# Android 15 and later read the profile at this path during every installation.
INSTALL_PROFILE = "assets/art-profile/baseline.prof"

# One process packs entries of this many bytes; a larger entry has a process of its own.
PACK_GROUP_BYTES = 256 * 1024

# Packed entries that no build has used for this long are removed from the cache.
CACHE_DAYS = 30

# An entry of a ZIP file, with the file it is in.
Entry = tuple[Path, zipfile.ZipInfo]


def run_checked(cmd: list[str]) -> str:
    result = subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8", errors="replace")
    if result.returncode != 0:
        display = ["<redacted>" if i > 0 and cmd[i - 1] == "--ks-pass" else arg for i, arg in enumerate(cmd)]
        raise SystemExit(
            f"Command failed ({result.returncode}): {' '.join(display)}\n"
            f"{result.stdout}{result.stderr}"
        )
    return result.stdout


def read_entries(path: Path) -> list[Entry]:
    with zipfile.ZipFile(path) as archive:
        return [(path, info) for info in archive.infolist()]


def read_data(entry: Entry) -> bytes:
    """Returns the data of an entry as it is stored in the ZIP file, compressed or not."""
    source, info = entry
    with source.open("rb") as src:
        src.seek(info.header_offset + 26)
        src.seek(sum(struct.unpack("<HH", src.read(4))), 1)
        return src.read(info.compress_size)


def copy_entries(entries: list[Entry], target: Path) -> None:
    """Writes a ZIP file from entries of other ZIP files, whose data is copied as it is, compressed or not."""
    directory: list[bytes] = []
    with target.open("wb") as out:
        for source, info in entries:
            data = read_data((source, info))
            name = info.filename.encode("utf-8")
            year, month, day, hour, minute, second = info.date_time
            # The fields that the local header and the central directory have in common. Bit 3 (data
            # descriptor) is cleared, because the exact checksum and sizes are written here.
            common = struct.pack(
                "<HHHHHIIIHH",
                max(info.extract_version, 20),
                info.flag_bits & ~0x0008,
                info.compress_type,
                (hour << 11) | (minute << 5) | (second // 2),
                ((year - 1980) << 9) | (month << 5) | day,
                info.CRC,
                info.compress_size,
                info.file_size,
                len(name),
                0,
            )
            directory.append(
                b"PK\x01\x02" + struct.pack("<H", max(info.create_version, 20)) + common
                + struct.pack("<HHHII", 0, 0, info.internal_attr, info.external_attr, out.tell()) + name
            )
            out.write(b"PK\x03\x04" + common + name + data)
        offset = out.tell()
        out.write(b"".join(directory))
        size = out.tell() - offset
        out.write(struct.pack("<4sHHHHIIH", b"PK\x05\x06", 0, 0, len(directory), len(directory), size, offset, 0))


def cached_entry(entry: Entry, cache: Path) -> Path:
    """The file in the cache that holds this entry packed: a ZIP file named after the entry's name and content."""
    with zipfile.ZipFile(entry[0]) as archive:
        content = archive.read(entry[1])
    return cache / f"{hashlib.sha256(entry[1].filename.encode() + bytes(1) + content).hexdigest()}.zip"


def pack_entries(entries: list[Entry], zipalign: str, folder: Path, cache: Path) -> list[Entry]:
    """Compresses the compressed entries again with Zopfli: the same format and content, 2 to 5 % smaller.

    Few entries change from one build to the next, and the APKs of both ABIs hold the same code, so
    each packed entry is kept in the cache and compressed only once. zipalign works on one entry after
    the other, so several processes share the rest. The largest one, classes.dex, takes about 20
    seconds and decides how long this takes.
    """
    compressed = [entry for entry in entries if entry[1].compress_type != zipfile.ZIP_STORED]
    cache.mkdir(parents=True, exist_ok=True)
    for old in cache.glob("*.zip"):
        if time.time() - old.stat().st_mtime > CACHE_DAYS * 86400:
            old.unlink(missing_ok=True)

    with ThreadPoolExecutor() as pool:
        places = dict(zip((info.filename for _, info in compressed), pool.map(lambda entry: cached_entry(entry, cache), compressed)))
        groups: list[list[Entry]] = []
        room = 0
        for entry in compressed:
            place = places[entry[1].filename]
            if place.is_file():
                os.utime(place)
                continue
            if room <= 0:
                groups.append([])
                room = PACK_GROUP_BYTES
            groups[-1].append(entry)
            room -= entry[1].file_size

        def pack(number: int) -> None:
            before, after = folder / f"{number}.zip", folder / f"{number}-packed.zip"
            copy_entries(groups[number], before)
            run_checked([zipalign, "-f", "-z", "4", str(before), str(after)])
            for packed in read_entries(after):
                place = places[packed[1].filename]
                # Two builds may write the same entry at once; each moves a complete file into place.
                part = folder / f"{place.stem}.part"
                copy_entries([packed], part)
                part.replace(place)

        list(pool.map(pack, range(len(groups))))
        packed = dict(zip(places, pool.map(lambda place: read_entries(place)[0], places.values())))
    return [packed.get(info.filename, (path, info)) for path, info in entries]


def check_content(entries: list[Entry], apk: Path) -> None:
    """Unpacks every entry of the APK and compares its checksum with the one in the APK that Gradle built."""
    with zipfile.ZipFile(apk) as archive:
        damaged = archive.testzip()
        checksums = {info.filename: info.CRC for info in archive.infolist()}
    if damaged or checksums != {info.filename: info.CRC for _, info in entries}:
        raise SystemExit(f"The packed APK differs from the one that Gradle built: {damaged or 'entries'}")


def profile_entry(dex_metadata: Path, folder: Path) -> Entry:
    """Returns the baseline profile of a .dm file as an entry for the APK.

    With it the system compiles the code for the start and for playback while the app is installed.
    The profile in assets/dexopt/ is not read by the system: the app passes it on after its first
    start, and the code is compiled the next time the phone is idle and charging.
    """
    holder = folder / "profile.zip"
    with zipfile.ZipFile(dex_metadata) as source, zipfile.ZipFile(holder, "w") as target:
        target.writestr(zipfile.ZipInfo(INSTALL_PROFILE), source.read("primary.prof"), zipfile.ZIP_DEFLATED)
    return read_entries(holder)[0]


def main() -> int:
    script_dir = Path(__file__).resolve().parent
    android_dir = script_dir.parents[1]
    repo_root = android_dir.parent

    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path, help="Input APK produced by Gradle")
    parser.add_argument(
        "--output",
        type=Path,
        default=None,
        help="Output APK path (default: <input>-direct.apk next to input)",
    )
    parser.add_argument(
        "--release",
        action="store_true",
        help="Sign with tools/signing/spotishit-update.keystore instead of the debug keystore",
    )
    parser.add_argument(
        "--profile",
        type=Path,
        default=None,
        help="The .dm of the APK in the format of Android 12 and later, whose profile goes into the APK",
    )
    parser.add_argument(
        "--fast",
        action="store_true",
        help="Keep the compression of the input, for an APK that is not published (about 3 %% larger, same content)",
    )
    parser.add_argument(
        "--cache",
        type=Path,
        default=android_dir / "build/packed-entries",
        help="Folder that keeps the packed entries for later builds",
    )
    parser.add_argument(
        "--build-tools",
        type=Path,
        default=repo_root / "tools/android-build-tools-36.0.0/android-16",
        help="Folder of the Android SDK build tools (zipalign and apksigner)",
    )
    parser.add_argument(
        "--java",
        type=Path,
        default=repo_root / "tools/temurin-jdk21/jdk-21.0.12+8/bin/java",
        help="Java program that runs apksigner",
    )
    parser.add_argument("--keystore", type=Path, default=None, help="Explicit keystore path")
    parser.add_argument("--ks-alias", default="androiddebugkey")
    parser.add_argument("--ks-pass", default="pass:android")
    args = parser.parse_args()

    input_apk = args.apk.resolve()
    if not input_apk.is_file():
        raise SystemExit(f"Input APK not found: {input_apk}")

    output_apk = (
        args.output.resolve()
        if args.output
        else input_apk.with_name(f"{input_apk.stem}-direct{input_apk.suffix}")
    )

    if args.keystore is not None:
        keystore = args.keystore.resolve()
    elif args.release:
        keystore = (repo_root / "tools/signing/spotishit-update.keystore").resolve()
    else:
        keystore = (Path.home() / ".android/debug.keystore").resolve()

    if not keystore.is_file():
        raise SystemExit(f"Keystore not found: {keystore}")

    zipalign = shutil.which("zipalign", path=args.build_tools)
    if zipalign is None:
        raise SystemExit(f"zipalign not found in {args.build_tools}")
    apksigner = [str(args.java), "-jar", str(args.build_tools / "lib/apksigner.jar")]

    output_apk.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="spotishit-inject-", dir=output_apk.parent) as tmp_dir:
        tmp = Path(tmp_dir)
        repacked = tmp / "repacked.apk"
        aligned = tmp / "aligned.apk"
        signed = tmp / "signed.apk"

        entries = [entry for entry in read_entries(input_apk) if not SIG_ENTRY_RE.match(entry[1].filename)]
        if args.profile is not None:
            entries.append(profile_entry(args.profile, tmp))
        copy_entries(entries if args.fast else pack_entries(entries, zipalign, tmp, args.cache), repacked)
        check_content(entries, repacked)
        run_checked([zipalign, "-f", "-P", "16", "4", str(repacked), str(aligned)])

        run_checked(
            [
                *apksigner,
                "sign",
                # Android 8 and later, which the app requires, read the newer schemes (v2 and v3).
                "--v1-signing-enabled",
                "false",
                "--ks",
                str(keystore),
                "--ks-key-alias",
                args.ks_alias,
                "--ks-pass",
                args.ks_pass,
                "--out",
                str(signed),
                str(aligned),
            ]
        )
        if args.release:
            run_checked([zipalign, "-c", "-P", "16", "4", str(signed)])
            certs = run_checked([*apksigner, "verify", "--print-certs", str(signed)])
            signers = re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([0-9a-f]+)$", certs, re.MULTILINE)
            if signers != [UPDATE_SIGNER]:
                raise SystemExit("APK signing certificate does not match the Spotishit update key")
        signed.replace(output_apk)
        output_apk.with_suffix(".apk.idsig").unlink(missing_ok=True)

    print(f"Packed, aligned and signed -> {output_apk}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
