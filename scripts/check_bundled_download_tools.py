#!/usr/bin/env python3
"""Check the exact curl/wget deb bundle, including bytes in the final APK.

No SDK or third-party Python dependencies. This is an integrity gate, not an
ABI/runtime test; reproduce offline installation as documented in BUILDING.md.
"""
import argparse
from collections import Counter
import gzip
import hashlib
import json
from pathlib import Path
import re
import sys
import zipfile

REL = 'deb-offline/download-tools/'
MANIFEST = REL + 'manifest.json'
ROOTFS = 'ubuntu-base.tar.gz'
NAME = re.compile(r'[A-Za-z0-9][A-Za-z0-9.+_~%:-]*\.deb\Z')
HASH = re.compile(r'[a-f0-9]{64}\Z')


def require(ok, message):
    if not ok:
        raise ValueError(message)


def load_manifest(raw):
    def no_duplicate_keys(pairs):
        result = {}
        for key, value in pairs:
            require(key not in result, 'duplicate JSON key: ' + key)
            result[key] = value
        return result

    data = json.loads(raw, object_pairs_hook=no_duplicate_keys)
    require(data.get('schema') == 1, 'unsupported bundle schema')
    require(data.get('architecture') == 'arm64', 'bundle must target arm64')
    require(isinstance(data.get('rootfs_sha256'), str) and HASH.fullmatch(data['rootfs_sha256']), 'invalid rootfs hash')
    packages = data.get('packages')
    require(isinstance(packages, list) and packages, 'empty/missing package list')
    filenames, names = set(), set()
    for package in packages:
        filename = package.get('filename', '')
        name = package.get('package', '')
        require(isinstance(filename, str) and NAME.fullmatch(filename), 'unsafe deb filename')
        require(filename not in filenames, 'duplicate deb: ' + filename)
        require(isinstance(name, str) and re.fullmatch(r'[a-z0-9][a-z0-9+.-]+', name), 'invalid package name')
        require(name not in names, 'duplicate package: ' + name)
        require(filename.startswith(name + '_'), 'package/filename mismatch: ' + filename)
        require(package.get('architecture') in ('arm64', 'all'), 'wrong package architecture: ' + filename)
        require(isinstance(package.get('version'), str) and package['version'], 'missing package version')
        require(type(package.get('size')) is int and package['size'] > 0, 'invalid package size')
        require(isinstance(package.get('sha256'), str) and HASH.fullmatch(package['sha256']), 'invalid package hash')
        filenames.add(filename)
        names.add(name)
    require({'curl', 'wget'} <= names, 'curl and wget must both be bundled')
    return data


def check_bytes(raw, package):
    name = package['filename']
    require(raw.startswith(b'!<arch>\n'), 'invalid deb magic: ' + name)
    require(len(raw) == package['size'], 'deb size mismatch: ' + name)
    require(hashlib.sha256(raw).hexdigest() == package['sha256'], 'deb SHA256 mismatch: ' + name)


def verify(assets, apk=None):
    assets = Path(assets)
    manifest_bytes = (assets / MANIFEST).read_bytes()
    manifest = load_manifest(manifest_bytes)
    packages = manifest['packages']
    expected = {p['filename'] for p in packages}
    actual = {p.name for p in (assets / REL).iterdir() if p.name.endswith('.deb')}
    require(actual == expected, 'source deb set mismatch; missing=' + str(sorted(expected - actual)) + ' extra=' + str(sorted(actual - expected)))
    require(hashlib.sha256((assets / ROOTFS).read_bytes()).hexdigest() == manifest['rootfs_sha256'], 'factory rootfs changed; re-resolve bundle dependencies')
    for package in packages:
        check_bytes((assets / REL / package['filename']).read_bytes(), package)
    if apk is not None:
        with zipfile.ZipFile(apk) as z:
            counts = Counter(z.namelist())
            require(not [name for name, count in counts.items() if count > 1], 'duplicate ZIP entry in APK')
            require(z.read('assets/' + MANIFEST) == manifest_bytes, 'APK manifest differs from source manifest')
            prefix = 'assets/' + REL
            actual = {name[len(prefix):] for name in counts if name.startswith(prefix) and name.endswith('.deb')}
            require(actual == expected, 'APK deb set mismatch; missing=' + str(sorted(expected - actual)) + ' extra=' + str(sorted(actual - expected)))
            for package in packages:
                check_bytes(z.read(prefix + package['filename']), package)
            gz_name = 'assets/' + ROOTFS
            tar_name = gz_name.removesuffix('.gz')
            present = [name for name in (gz_name, tar_name) if name in counts]
            require(len(present) == 1, 'APK must contain exactly one factory rootfs asset')
            if present[0] == gz_name:
                expected_hash = manifest['rootfs_sha256']
            else:
                # AAPT may gunzip the asset; compare tar bytes, not just its name.
                with gzip.open(assets / ROOTFS, 'rb') as original:
                    expected_hash = hashlib.file_digest(original, 'sha256').hexdigest()
            with z.open(present[0]) as packed:
                actual_hash = hashlib.file_digest(packed, 'sha256').hexdigest()
            require(actual_hash == expected_hash, 'APK factory rootfs mismatch')
    return len(packages), sum(p['size'] for p in packages)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--assets', type=Path, default=Path(__file__).resolve().parents[1] / 'src/android/app/src/main/assets')
    parser.add_argument('--apk', type=Path, help='also check packaged assets against source')
    args = parser.parse_args()
    try:
        count, size = verify(args.assets, args.apk)
    except (OSError, ValueError, KeyError, TypeError, zipfile.BadZipFile) as error:
        print('FAIL: bundled download tools: ' + str(error), file=sys.stderr)
        return 1
    print(f'PASS: bundled curl/wget — {count} debs, {size:,} bytes, exact set/SHA256/rootfs verified' + (' (source + APK)' if args.apk else ' (source)'))
    return 0


if __name__ == '__main__':
    sys.exit(main())
