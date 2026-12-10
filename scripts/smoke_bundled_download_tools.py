#!/usr/bin/env python3
"""Native arm64 smoke test in a DISPOSABLE rootfs, never in the host root.

Requires an arm64 Linux chroot (root or PRoot chroot emulation), dpkg-deb and
Python 3. This does not execute Android instrumentation or the app boot path.
"""
import argparse
import json
import os
from pathlib import Path
import platform
import shutil
import subprocess
import tarfile
import tempfile

REPO = Path(__file__).resolve().parents[1]
ASSETS = REPO / 'src/android/app/src/main/assets'


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--keep', type=Path, help='keep disposable rootfs at a NEW path (must not exist)')
    args = parser.parse_args()
    if platform.machine() not in ('aarch64', 'arm64'):
        parser.error('native arm64 host required (or arrange an arm64 VM first)')
    if not shutil.which('chroot'):
        parser.error('chroot not available')
    subprocess.run(['python3', str(REPO / 'scripts/check_bundled_download_tools.py')], check=True)
    if args.keep:
        root = args.keep.resolve()
        root.mkdir(parents=True, exist_ok=False)
        temp = None
    else:
        temp = tempfile.TemporaryDirectory(prefix='minis-download-smoke-')
        root = Path(temp.name)
    try:
        with tarfile.open(ASSETS / 'ubuntu-base.tar.gz', 'r:gz') as tar:
            # The archive is pinned by the manifest and contains normal rootfs
            # symlinks; only extract into this newly created disposable tree.
            tar.extractall(root)
        env = os.environ.copy()
        env.update(TMPDIR='/tmp', TMP='/tmp', TEMP='/tmp', TEMPDIR='/tmp',
                   PATH='/usr/sbin:/usr/bin:/sbin:/bin')

        def guest(script):
            return subprocess.run(['chroot', str(root), '/bin/sh', '-c', script],
                                  env=env, text=True, capture_output=True, timeout=240)

        def require(result, label):
            print(f'--- {label}: rc={result.returncode} ---', flush=True)
            print(result.stdout, end='', flush=True)
            print(result.stderr, end='', flush=True)
            if result.returncode:
                raise RuntimeError(label + ' failed')
            return result

        missing = guest('test ! -e /usr/bin/curl && test ! -e /usr/bin/wget')
        require(missing, 'factory contains neither curl nor wget')
        for directory, paths in (
            ('deb-offline', sorted((ASSETS / 'deb-offline').glob('*.deb'))),
            ('deb-download-tools', sorted((ASSETS / 'deb-offline/download-tools').glob('*.deb'))),
        ):
            stage = root / 'tmp' / directory
            stage.mkdir(parents=True)
            for path in paths:
                shutil.copyfile(path, stage / path.name)
        require(guest('TMPDIR=/tmp/ DEBIAN_FRONTEND=noninteractive dpkg -i /tmp/deb-offline/*.deb'), 'existing offline CA bootstrap')
        install = 'TMPDIR=/tmp/ DEBIAN_FRONTEND=noninteractive dpkg --refuse-downgrade --force-confdef --force-confold -i /tmp/deb-download-tools/*.deb'
        require(guest(install), 'offline download-tool installation')
        probe = '/usr/bin/curl --version >/dev/null 2>&1 && /usr/bin/wget --version >/dev/null 2>&1'
        require(guest(probe), 'both runtime probes')
        audit = require(guest('dpkg --audit'), 'dpkg audit')
        if audit.stdout.strip():
            raise RuntimeError('dpkg audit must be empty')
        require(guest('/usr/bin/curl --version | head -1; /usr/bin/wget --version | head -1'), 'versions')
        # Files still exist but the ELF dependency is gone: probe must fail,
        # and re-installing the SAME deb version must repair it.
        library = root / 'usr/lib/aarch64-linux-gnu/libcurl.so.4'
        library.unlink()
        if guest(probe).returncode == 0:
            raise RuntimeError('missing libcurl incorrectly passed runtime probe')
        require(guest(install), 'repair missing shared library at same version')
        require(guest(probe), 'repaired runtime probes')
        # Preserve local configuration during a repair.
        wgetrc = root / 'etc/wgetrc'
        with wgetrc.open('a') as output:
            output.write('\n# MINIS_USER_SMOKE_CONFIG\n')
        require(guest(install), 'idempotent reinstall')
        if 'MINIS_USER_SMOKE_CONFIG' not in wgetrc.read_text():
            raise RuntimeError('user wgetrc was overwritten')
        audit = require(guest('dpkg --audit'), 'final dpkg audit')
        if audit.stdout.strip():
            raise RuntimeError('final dpkg audit must be empty')
        print(json.dumps({'result': 'PASS', 'checks': ['fresh-install-local-only', 'curl-version', 'wget-version', 'missing-library-detected', 'same-version-repair', 'idempotent-reinstall', 'user-wgetrc-preserved', 'dpkg-audit-empty'], 'rootfs': str(root)}, ensure_ascii=False))
    finally:
        if temp is not None:
            temp.cleanup()


if __name__ == '__main__':
    main()
