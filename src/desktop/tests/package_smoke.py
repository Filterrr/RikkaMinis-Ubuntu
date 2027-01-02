#!/usr/bin/env python3
"""Validate an actual electron-builder unpacked directory, then run its real JVM twice.
Static inspection accepts Linux unpacked, Windows unpacked, and macOS .app layouts.
Dynamic acceptance currently runs on Linux only; static success is NOT runtime success.
Keep this file adjacent to native_smoke.py when copying into src/desktop/tests.
"""
import json
from pathlib import Path
import platform
import plistlib
import struct
import zipfile
from native_smoke import parser, require, run, sha256, elf_arch


def architectures(path):
    with open(path, 'rb') as f:
        head = f.read(4096)
        if head[:4] == b'\x7fELF':
            return {elf_arch(path)}
        if head[:2] == b'MZ':
            offset = struct.unpack_from('<I', head, 0x3c)[0]
            f.seek(offset)
            pe = f.read(6)
            require(pe[:4] == b'PE\0\0', 'Invalid PE signature')
            machine = struct.unpack_from('<H', pe, 4)[0]
            return {{0xaa64:'arm64', 0x8664:'x64', 0x14c:'ia32'}.get(machine, str(machine))}
        magic = head[:4]
        mapping = {0x100000c:'arm64', 0x1000007:'x64'}
        if magic in (b'\xcf\xfa\xed\xfe', b'\xfe\xed\xfa\xcf'):
            cpu = struct.unpack_from('<I' if magic[0] == 0xcf else '>I', head, 4)[0]
            return {mapping.get(cpu, str(cpu))}
        if magic in (b'\xca\xfe\xba\xbe', b'\xca\xfe\xba\xbf'):
            count = struct.unpack_from('>I', head, 4)[0]
            stride = 32 if magic[-1] == 0xbf else 20
            return {mapping.get(struct.unpack_from('>I', head, 8+i*stride)[0], 'unknown') for i in range(count)}
    raise RuntimeError('Unrecognized executable architecture')


def binary_platform(path):
    with open(path, 'rb') as f:
        magic = f.read(4)
    if magic == b'\x7fELF':
        return 'linux'
    if magic[:2] == b'MZ':
        return 'win32'
    if magic in (b'\xcf\xfa\xed\xfe', b'\xfe\xed\xfa\xcf', b'\xca\xfe\xba\xbe', b'\xca\xfe\xba\xbf'):
        return 'darwin'
    raise RuntimeError('Unrecognized executable platform')


def asar_files(path):
    with open(path, 'rb') as f:
        prefix = f.read(16)
        require(len(prefix) == 16, 'Truncated app.asar header')
        size = struct.unpack_from('<I', prefix, 12)[0]
        require(0 < size < 16*1024*1024, 'Invalid app.asar metadata size')
        header = json.loads(f.read(size))
    def walk(tree, prefix=''):
        for name, entry in tree.get('files', {}).items():
            full = prefix + name
            if 'files' in entry:
                yield from walk(entry, full+'/')
            else:
                yield full
    return set(walk(header))


def inspect(unpacked):
    root = unpacked.resolve()
    require(root.is_dir(), 'Unpacked path must be a real directory')
    if root.suffix == '.app':
        resources = root/'Contents/Resources'
        with open(root/'Contents/Info.plist', 'rb') as f:
            info = plistlib.load(f)
        executable = root/'Contents/MacOS'/info['CFBundleExecutable']
        target = 'darwin'
    else:
        resources = root/'resources'
        windows = list(root.glob('*.exe'))
        if windows:
            candidates = [p for p in windows if not p.name.lower().startswith(('uninstall', 'elevate'))]
            require(len(candidates) == 1, 'Ambiguous Windows executable')
            executable = candidates[0]
            target = 'win32'
        else:
            executable = root/'rikkaminis'
            target = 'linux'
    require(executable.is_file(), 'App executable missing')
    asar = resources/'app.asar'
    files = asar_files(asar)
    for name in ('package.json', 'electron/main.cjs', 'electron/preload.cjs', 'electron/service.cjs', 'electron/policy.cjs', 'renderer/index.html'):
        require(name in files, 'Required production file absent in app.asar: '+name)
    java = resources/'runtime/bin'/('java.exe' if target == 'win32' else 'java')
    app_platform, java_platform = binary_platform(executable), binary_platform(java)
    require(app_platform == target, f'App executable platform mismatches package layout: {app_platform} != {target}')
    require(java_platform == target, f'Bundled JVM platform mismatches app: {java_platform} != {target}')
    app_arch, java_arch = architectures(executable), architectures(java)
    require(app_arch <= java_arch, 'Bundled JVM architecture mismatches app')
    jars = sorted((resources/'service/lib').glob('*.jar'))
    require(bool(jars), 'Service lib JARs missing')
    entries = set()
    entries_by_jar = {}
    jar_evidence = []
    for jar in jars:
        with zipfile.ZipFile(jar) as z:
            require(z.testzip() is None, 'Corrupt JAR: '+jar.name)
            entries_by_jar[jar.name] = set(z.namelist())
            entries.update(entries_by_jar[jar.name])
        jar_evidence.append({'name': jar.name, 'sha256': sha256(jar)})
    require('com/rikkaminis/desktop/MainKt.class' in entries, 'Desktop service main class missing')
    require(any('shared' in p.name for p in jars), 'Shared core JAR missing')
    for name in ('DesktopAutomation', 'AutomationDefinitions', 'AutomationHistory'):
        require('com/rikkaminis/desktop/'+name+'.class' in entries_by_jar.get('service.jar', set()), 'Automation service class missing or in wrong JAR: '+name)
    require('com/openminis/core/AutomationPolicy.class' in entries_by_jar.get('shared-core.jar', set()), 'Automation policy missing from shared core JAR')
    return executable, {'unpacked':str(root), 'platform':target,
        'appBinaryPlatform':app_platform, 'javaBinaryPlatform':java_platform,
        'appArch': sorted(app_arch), 'javaArch': sorted(java_arch), 'java':str(java.resolve()), 'appAsar':str(asar),
        'appAsarSHA256':sha256(asar), 'javaSHA256':sha256(java), 'jars':jar_evidence,
        'staticPassed':True, 'staticDoesNotProveRuntime':True}


def main():
    p = parser(__doc__)
    p.add_argument('--unpacked', type=Path, required=True)
    p.add_argument('--static-only', action='store_true')
    args = p.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    try:
        executable, evidence = inspect(args.unpacked)
        (args.output/'package-static.json').write_text(json.dumps(evidence, indent=2)+'\n')
        if args.static_only:
            print(json.dumps({'staticPassed':True, 'runtimeTested':False, 'platform':evidence['platform']}))
            return 0
        require(platform.system() == 'Linux' and evidence['platform'] == 'linux', 'Dynamic package smoke currently requires Linux; use --static-only elsewhere')
        return run(args, executable, evidence)
    except Exception as exc:
        report = {'staticPassed':False, 'runtimeTested':False, 'failure':str(exc)[:400]}
        (args.output/'package-static-failure.json').write_text(json.dumps(report, indent=2)+'\n')
        print(json.dumps(report))
        return 1


if __name__ == '__main__':
    raise SystemExit(main())
