#!/usr/bin/env python3
"""Stage and publish one same-run Mobile + Desktop release (standard library only).

Staging is offline. Only the explicit ``publish`` command calls GitHub through gh.
The legacy android-latest tag is retained; BUILD-INFO.json identifies the source.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
TAG = 'android-latest'
INFO = 'BUILD-INFO.json'
METADATA = 'BUILD-METADATA.json'
SUMS = 'SHA256SUMS'
APK = 'RikkaMinis-arm64-v8a.apk'
ARTIFACTS = {
    'mobile': 'RikkaMinis-apk',
    'win-x64': 'RikkaMinis-desktop-win-x64-unsigned',
    'linux-x64': 'RikkaMinis-desktop-linux-x64-unsigned',
    'mac-arm64': 'RikkaMinis-desktop-mac-arm64-unsigned',
}
# electron-builder maps ${arch} per format: AppImage=x86_64, deb=amd64.
FORMATS = {
    'win-x64': (('win', 'x64', 'exe'), ('win', 'x64', 'zip')),
    'linux-x64': (('linux', 'x86_64', 'AppImage'), ('linux', 'amd64', 'deb'), ('linux', 'x64', 'zip')),
    'mac-arm64': (('mac', 'arm64', 'dmg'), ('mac', 'arm64', 'zip')),
}
MANAGED_DESKTOP = re.compile(
    r'RikkaMinis-\d+\.\d+\.\d+(?:-beta\.(\d+))?-'
    r'(?:win-x64\.(?:exe|zip)|linux-(?:x86_64\.AppImage|amd64\.deb|x64\.zip)|mac-arm64\.(?:dmg|zip))\Z'
)
SAFE_NAME = re.compile(r'[A-Za-z0-9][A-Za-z0-9._-]*\Z')


def need(condition, message):
    if not condition:
        raise ValueError(message)


def digest(path):
    sha = hashlib.sha256()
    with Path(path).open('rb') as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b''):
            sha.update(chunk)
    return sha.hexdigest()


def write_json(path, value):
    Path(path).write_text(json.dumps(value, ensure_ascii=False, indent=2, sort_keys=True) + '\n', encoding='utf-8')


def positive(value, name):
    need(isinstance(value, str) and re.fullmatch(r'[1-9][0-9]*', value), 'Invalid ' + name)
    return int(value)


def context(env=None):
    env = os.environ if env is None else env
    repo = env.get('GITHUB_REPOSITORY', '')
    sha = env.get('GITHUB_SHA', '')
    need(re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9_.-]*/[A-Za-z0-9][A-Za-z0-9_.-]*', repo),
         'Invalid GITHUB_REPOSITORY')
    need(re.fullmatch(r'[0-9a-f]{40}', sha), 'Invalid GITHUB_SHA')
    run_id = env.get('GITHUB_RUN_ID', '')
    positive(run_id, 'GITHUB_RUN_ID')
    return {'repository': repo, 'sourceSha': sha, 'runId': run_id,
            'runNumber': positive(env.get('GITHUB_RUN_NUMBER', ''), 'GITHUB_RUN_NUMBER'),
            'runAttempt': positive(env.get('GITHUB_RUN_ATTEMPT', ''), 'GITHUB_RUN_ATTEMPT')}


def desktop_version(ctx, repo=ROOT):
    base = json.loads((repo / 'src/desktop/package.json').read_text(encoding='utf-8'))['version']
    need(isinstance(base, str) and re.fullmatch(r'(?:0|[1-9]\d*)\.(?:0|[1-9]\d*)\.(?:0|[1-9]\d*)', base),
         'Desktop package.json must contain a stable three-part base version')
    return f"{base}-beta.{ctx['runNumber']}"


def package_names(target, version):
    if target == 'mobile':
        return (APK,)
    need(target in FORMATS, 'Unknown artifact target')
    return tuple(f'RikkaMinis-{version}-{platform}-{arch}.{ext}' for platform, arch, ext in FORMATS[target])


def metadata(ctx, target, repo=ROOT):
    data = {'schema': 1, **ctx, 'target': target}
    if target == 'mobile':
        data.update(version=f"1.0.0-beta.{ctx['runNumber']}", versionCode=220000000 + ctx['runNumber'])
    else:
        data['version'] = desktop_version(ctx, repo)
    return data


def regular_files(directory):
    directory = Path(directory)
    need(directory.is_dir() and not directory.is_symlink(), 'Expected a real artifact directory: ' + str(directory))
    files = {}
    for path in directory.iterdir():
        need(path.is_file() and not path.is_symlink() and SAFE_NAME.fullmatch(path.name),
             'Unsafe, nested or non-file artifact entry: ' + path.name)
        need(path.stat().st_size > 0, 'Empty artifact file: ' + path.name)
        files[path.name] = path
    return files


def write_sums(directory):
    files = regular_files(directory)
    lines = [f'{digest(path)}  {name}\n' for name, path in sorted(files.items()) if name != SUMS]
    (Path(directory) / SUMS).write_text(''.join(lines), encoding='utf-8')


def verify_sums(directory, expected):
    files = regular_files(directory)
    need(set(files) == set(expected) | {SUMS}, 'Missing or unexpected artifact files')
    rows = files[SUMS].read_text(encoding='utf-8').splitlines()
    need(bool(rows), 'Empty checksum manifest')
    listed = set()
    for row in rows:
        match = re.fullmatch(r'([0-9a-f]{64})  ([A-Za-z0-9][A-Za-z0-9._-]*)', row)
        need(match is not None, 'Unsafe or malformed checksum line')
        sha, name = match.groups()
        need(name in expected and name not in listed, 'Unknown or duplicate checksum file: ' + name)
        listed.add(name)
        need(digest(files[name]) == sha, 'Checksum mismatch: ' + name)
    need(listed == set(expected), 'Incomplete checksum manifest')
    return files


def stage(source, output, target, ctx, repo=ROOT):
    source, output = Path(source), Path(output)
    need(not output.exists(), 'Staging output already exists; use a fresh directory')
    data = metadata(ctx, target, repo)
    names = package_names(target, data['version'])
    inputs = []
    if target == 'mobile':
        # Use AGP's actual output version rather than trusting an invented label.
        agp = json.loads((source / 'output-metadata.json').read_text(encoding='utf-8'))
        elements = agp.get('elements', [])
        need(len(elements) == 1, 'Expected one universal arm64 APK output')
        entry = elements[0]
        need(entry.get('outputFile') == 'app-release.apk' and entry.get('versionName') == data['version']
             and entry.get('versionCode') == data['versionCode'], 'APK output metadata version mismatch')
        inputs = [(source / 'app-release.apk', APK)]
    else:
        # Builder may also emit blockmaps and update YAML; none enter the artifact.
        for name, (_, _, ext) in zip(names, FORMATS[target]):
            matches = [p for p in source.iterdir() if p.name.endswith('.' + ext)]
            need(len(matches) == 1 and matches[0].name == name, 'Unexpected package set for .' + ext)
            inputs.append((matches[0], name))
    for path, _ in inputs:
        need(path.is_file() and not path.is_symlink() and path.stat().st_size > 0, 'Invalid package: ' + path.name)
    output.mkdir(parents=True)
    for path, name in inputs:
        shutil.copyfile(path, output / name)
    write_json(output / METADATA, data)
    write_sums(output)
    verify_artifact(output, target, ctx, repo)


def verify_artifact(directory, target, ctx, repo=ROOT):
    # Version, exact basenames and checksums are all checked before any copy.
    wanted = metadata(ctx, target, repo)
    names = package_names(target, wanted['version'])
    files = verify_sums(directory, set(names) | {METADATA})
    actual = json.loads(files[METADATA].read_text(encoding='utf-8'))
    need(isinstance(actual, dict), 'Invalid artifact metadata')
    attempt = actual.get('runAttempt')
    need(type(attempt) is int and 1 <= attempt <= ctx['runAttempt'], 'Invalid artifact build attempt')
    # GitHub "re-run failed jobs" reuses earlier successful jobs from this run.
    wanted['runAttempt'] = attempt
    need(actual == wanted, 'Artifact provenance mismatch: ' + target)
    return actual, [files[name] for name in names]


def release_notes(info):
    artifacts = info['artifacts']
    mobile = next(row for row in artifacts if row['target'] == 'mobile')
    desktop = next(row for row in artifacts if row['target'] == 'win-x64')
    repo, sha, run_id = info['repository'], info['sourceSha'], info['runId']
    return f'''Automated **Mobile + Desktop** build from the same source commit and workflow run.

- Android: `{mobile['version']}` · versionCode `{mobile['versionCode']}` · arm64-v8a
- Desktop: `{desktop['version']}` · Windows x64 / Linux x64 / macOS arm64
- Source: [{sha}](https://github.com/{repo}/tree/{sha})
- Build: https://github.com/{repo}/actions/runs/{run_id}
- Verification: download `SHA256SUMS` with the packages; provenance is in `BUILD-INFO.json`.

| Platform | Downloads |
| --- | --- |
| Android 8.0+ | `{APK}` |
| Windows x64 | NSIS `.exe`, portable `.zip` |
| Linux x64 | `.AppImage`, `.deb`, `.zip` (bundled Java) |
| macOS arm64 | `.dmg`, `.zip` (bundled Java) |

**Preview builds:** Android uses the existing fixed debug signing identity for upgrade continuity, not hardened production signing. Desktop has no publisher signing or Apple notarization. Package checks do not prove native installer/GUI acceptance or Mobile/Desktop feature parity. Back up data before upgrading.

The legacy `{TAG}` download URL is retained for compatibility. Its existing Git tag is not force-moved; use the source commit above and `BUILD-INFO.json`, not the tag's automatic source archive, to identify these binaries. A rolling release updates assets through separate API calls, not an atomic transaction; if publishing fails, retry the same run after checking its logs. Unknown manually attached assets are preserved. Successful jobs from earlier attempts of this **same run** may be reused; each artifact's build attempt is recorded.
'''


def assemble(source, output, ctx, repo=ROOT):
    source, output = Path(source), Path(output)
    need(not output.exists(), 'Release output already exists; use a fresh directory')
    need(source.is_dir() and not source.is_symlink(), 'Missing release input directory')
    entries = list(source.iterdir())
    need({p.name for p in entries} == set(ARTIFACTS.values()) and
         all(p.is_dir() and not p.is_symlink() for p in entries), 'Expected exactly four same-run artifacts')
    checked = [(target, *verify_artifact(source / artifact, target, ctx, repo))
               for target, artifact in ARTIFACTS.items()]
    names = [path.name for _, _, files in checked for path in files]
    need(len(names) == 8 and len(set(names)) == len(names), 'Expected eight unique release packages')
    # No partial output is created for an invalid input set.
    assets = output / 'assets'
    assets.mkdir(parents=True)
    rows = []
    for target, data, files in checked:
        row = {'artifact': ARTIFACTS[target], 'target': target, 'version': data['version'],
               'buildAttempt': data['runAttempt'], 'files': []}
        if target == 'mobile':
            row['versionCode'] = data['versionCode']
        for path in files:
            shutil.copyfile(path, assets / path.name)
            row['files'].append({'name': path.name, 'size': path.stat().st_size, 'sha256': digest(path)})
        rows.append(row)
    info = {'schema': 1, **ctx, 'tag': TAG, 'workflow': 'build-apk.yml', 'artifacts': rows}
    write_json(assets / INFO, info)
    write_sums(assets)
    (output / 'RELEASE-NOTES.md').write_text(release_notes(info), encoding='utf-8')
    verify_bundle(output, ctx, repo)
    return info


def verify_bundle(directory, ctx, repo=ROOT):
    directory = Path(directory)
    names = {APK}
    for target in FORMATS:
        names.update(package_names(target, desktop_version(ctx, repo)))
    files = verify_sums(directory / 'assets', names | {INFO})
    info = json.loads(files[INFO].read_text(encoding='utf-8'))
    need(set(info) == {'schema', *ctx, 'tag', 'workflow', 'artifacts'} and info.get('schema') == 1
         and info.get('tag') == TAG and info.get('workflow') == 'build-apk.yml', 'Invalid release metadata')
    for key, value in ctx.items():
        need(info.get(key) == value, 'Release provenance mismatch: ' + key)
    rows = info['artifacts']
    need(isinstance(rows, list) and len(rows) == 4 and all(isinstance(r, dict) for r in rows), 'Invalid artifact provenance')
    need([r.get('target') for r in rows] == list(ARTIFACTS), 'Invalid artifact target set')
    for row in rows:
        data = metadata(ctx, row['target'], repo)
        expected = {'artifact': ARTIFACTS[row['target']], 'target': row['target'], 'version': data['version'],
                    'buildAttempt': row.get('buildAttempt'), 'files': []}
        attempt = expected['buildAttempt']
        need(type(attempt) is int and 1 <= attempt <= ctx['runAttempt'], 'Invalid artifact attempt')
        if row['target'] == 'mobile':
            expected['versionCode'] = data['versionCode']
        for name in package_names(row['target'], data['version']):
            expected['files'].append({'name': name, 'size': files[name].stat().st_size, 'sha256': digest(files[name])})
        need(row == expected, 'Release file metadata mismatch: ' + row['target'])
    need((directory / 'RELEASE-NOTES.md').read_text(encoding='utf-8') == release_notes(info), 'Release notes mismatch')
    return info, files


class GitHub:
    """gh streams package uploads; no token values enter argv or logs."""
    def __init__(self, repository):
        self.repository = repository
        self.prefix = 'repos/' + repository

    def api(self, method, endpoint, data=None, optional=False, binary=False):
        command = ['gh', 'api', '--method', method, endpoint]
        if binary:
            command += ['-H', 'Accept: application/octet-stream']
        if data is not None:
            command += ['--input', '-']
        result = subprocess.run(command, input=None if data is None else json.dumps(data).encode(), capture_output=True)
        if result.returncode:
            if optional and re.search(rb'\bHTTP 404\b', result.stderr):
                return None
            raise RuntimeError(f'GitHub {method} failed: {endpoint} (exit {result.returncode})')
        if binary:
            return result.stdout
        return json.loads(result.stdout) if result.stdout.strip() else None

    def release(self):
        return self.api('GET', f'{self.prefix}/releases/tags/{TAG}', optional=True)

    def read_info(self, asset):
        return json.loads(self.api('GET', f"{self.prefix}/releases/assets/{asset['id']}", binary=True))

    def create(self, ctx):
        return self.api('POST', f'{self.prefix}/releases', {
            'tag_name': TAG, 'target_commitish': ctx['sourceSha'], 'name': 'RikkaMinis Mobile + Desktop (publishing)',
            'draft': True, 'prerelease': True,
        })

    def upload(self, path):
        result = subprocess.run(['gh', 'release', 'upload', TAG, str(path), '--clobber', '--repo', self.repository],
                                capture_output=True)
        need(result.returncode == 0, 'GitHub asset upload failed: ' + path.name)

    def delete(self, release, asset):
        self.api('DELETE', f"{self.prefix}/releases/assets/{asset['id']}")

    def finish(self, release, ctx, notes):
        self.api('PATCH', f"{self.prefix}/releases/{release['id']}", {
            'name': f"RikkaMinis Mobile + Desktop · beta.{ctx['runNumber']}", 'body': notes,
            'draft': False, 'prerelease': True,
        })


def prevent_rollback(release, github, ctx):
    if release is None:
        return
    assets = release['assets']
    infos = [asset for asset in assets if asset['name'] == INFO]
    need(len(infos) <= 1, 'Ambiguous existing release metadata')
    floor = 0
    # Versioned names survive an interrupted upload and establish a watermark
    # even if GitHub left an empty starter asset instead of readable metadata.
    for asset in assets:
        match = MANAGED_DESKTOP.fullmatch(asset['name'])
        if match and match[1]:
            floor = max(floor, int(match[1]))
    need(ctx['runNumber'] >= floor, 'Refusing to roll back a newer Mobile + Desktop release')
    if infos:
        if infos[0].get('state') == 'starter' and infos[0].get('size') == 0:
            need(floor > 0, 'Incomplete BUILD-INFO without a Desktop version watermark; manual review required')
            return  # Same/newer run repairs this asset via upload --clobber.
        # Uploaded but corrupt/unreadable provenance is NOT silently discarded.
        # An operator must investigate and repair it; ordinary retry is unsafe.
        previous = github.read_info(infos[0])
        need(isinstance(previous, dict) and previous.get('schema') == 1
             and previous.get('repository') == ctx['repository']
             and type(previous.get('runNumber')) is int and previous['runNumber'] > 0,
             'Unusable existing release metadata; refusing to erase provenance')
        floor = previous['runNumber']
        if floor == ctx['runNumber']:
            need(previous.get('runId') == ctx['runId'] and previous.get('sourceSha') == ctx['sourceSha'],
                 'Conflicting source for the same release run')
    need(ctx['runNumber'] >= floor, 'Refusing to roll back a newer Mobile + Desktop release')


def publish(directory, ctx, github, repo=ROOT, env=None):
    env = os.environ if env is None else env
    need(env.get('GITHUB_REF') == 'refs/heads/main' and env.get('RIKKA_BUILD_TARGET') == 'all'
         and env.get('GITHUB_EVENT_NAME') in ('push', 'workflow_dispatch'), 'Only main + all may publish')
    info, files = verify_bundle(directory, ctx, repo)
    release = github.release()
    prevent_rollback(release, github, ctx)
    if release is None:
        release = github.create(ctx)
    # Versioned Desktop uploads first. Stable APK/checksums switch only after
    # every Desktop upload succeeded. Existing public releases are not atomic.
    desktop = sorted(name for name in files if MANAGED_DESKTOP.fullmatch(name))
    for name in desktop:
        github.upload(files[name])
    prevent_rollback(github.release(), github, ctx)
    for name in (APK, INFO, SUMS):
        github.upload(files[name])
    current = github.release()
    remote = {asset['name']: asset for asset in current['assets']}
    need(len(remote) == len(current['assets']), 'Duplicate remote release asset names')
    for name, path in files.items():
        asset = remote.get(name)
        need(asset is not None and asset.get('state') == 'uploaded' and asset.get('size') == path.stat().st_size,
             'Remote release asset missing or incomplete: ' + name)
        need(asset.get('digest') == 'sha256:' + digest(path),
             'Remote digest missing or mismatch: ' + name)
    need(github.read_info(remote[INFO]) == info, 'Remote release provenance mismatch')
    # Delete only recognized stale Desktop packages, never unrelated manual assets.
    for name, asset in remote.items():
        if MANAGED_DESKTOP.fullmatch(name) and name not in files:
            github.delete(current, asset)
    notes = (Path(directory) / 'RELEASE-NOTES.md').read_text(encoding='utf-8')
    github.finish(current, ctx, notes)
    return f"https://github.com/{ctx['repository']}/releases/tag/{TAG}"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest='command', required=True)
    sub.add_parser('desktop-version')
    stage_parser = sub.add_parser('stage')
    stage_parser.add_argument('--target', choices=tuple(ARTIFACTS), required=True)
    stage_parser.add_argument('--source', type=Path, required=True)
    stage_parser.add_argument('--output', type=Path, required=True)
    assemble_parser = sub.add_parser('assemble')
    assemble_parser.add_argument('--input', type=Path, required=True)
    assemble_parser.add_argument('--output', type=Path, required=True)
    publish_parser = sub.add_parser('publish')
    publish_parser.add_argument('--bundle', type=Path, required=True)
    args = parser.parse_args()
    ctx = context()
    if args.command == 'desktop-version':
        print(desktop_version(ctx))
    elif args.command == 'stage':
        stage(args.source, args.output, args.target, ctx)
        print('Verified artifact: ' + ARTIFACTS[args.target])
    elif args.command == 'assemble':
        assemble(args.input, args.output, ctx)
        print('Verified unified release: 8 packages + BUILD-INFO.json + SHA256SUMS')
    else:
        print(publish(args.bundle, ctx, GitHub(ctx['repository'])))


if __name__ == '__main__':
    try:
        main()
    except (ValueError, OSError, KeyError, TypeError, RuntimeError, json.JSONDecodeError) as exc:
        print('Release bundle failed: ' + str(exc), file=sys.stderr)
        sys.exit(1)
