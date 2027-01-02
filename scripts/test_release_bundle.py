#!/usr/bin/env python3
"""Offline release contract tests; synthetic files never stand for real packages."""
from __future__ import annotations

import copy
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest import mock

import release_bundle as rb


class FakeGitHub:
    """In-memory GitHub API boundary, including interrupted uploads and retries."""
    def __init__(self, release=None):
        self.record = copy.deepcopy(release)
        self.data = {}
        self.mutations = []
        self.fail_on = None
        self.corrupt_digest = False
        self.digest_mode = 'present'
        self.leave_starter_on = None

    def release(self):
        return copy.deepcopy(self.record)

    def create(self, ctx):
        self.mutations.append(('create', ctx['sourceSha']))
        self.record = {'id': 1, 'assets': [], 'draft': True}
        return self.release()

    def read_info(self, asset):
        return json.loads(self.data[asset['name']])

    def upload(self, path):
        if path.name == self.leave_starter_on:
            self.record['assets'] = [row for row in self.record['assets'] if row['name'] != path.name]
            self.record['assets'].append({'id': 999, 'name': path.name, 'size': 0, 'state': 'starter'})
            self.data[path.name] = b''
            raise RuntimeError('synthetic failure after starter asset creation')
        if path.name == self.fail_on:
            raise RuntimeError('synthetic upload failure')
        self.mutations.append(('upload', path.name))
        self.data[path.name] = path.read_bytes()
        self.record['assets'] = [row for row in self.record['assets'] if row['name'] != path.name]
        self.record['assets'].append({'id': len(self.mutations) + 100, 'name': path.name,
                                     'size': path.stat().st_size, 'state': 'uploaded',
                                     'digest': 'sha256:' + ('0' * 64 if self.corrupt_digest else rb.digest(path))})
        if self.digest_mode == 'null':
            self.record['assets'][-1]['digest'] = None
        elif self.digest_mode == 'absent':
            self.record['assets'][-1].pop('digest')

    def delete(self, release, asset):
        self.mutations.append(('delete', asset['name']))
        self.record['assets'].remove(asset)
        self.data.pop(asset['name'], None)

    def finish(self, release, ctx, notes):
        self.mutations.append(('finish', ctx['runNumber']))
        self.record.update(body=notes, draft=False)


class ReleaseBundleTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory(prefix='release-bundle-test-')
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.repo = self.root / 'repo'
        package = self.repo / 'src/desktop/package.json'
        package.parent.mkdir(parents=True)
        rb.write_json(package, {'version': '0.1.0'})
        self.ctx = {'repository': 'example/RikkaMinis-Ubuntu', 'sourceSha': 'a' * 40,
                    'runId': '123456', 'runNumber': 42, 'runAttempt': 2}
        self.env = {'GITHUB_REF': 'refs/heads/main', 'RIKKA_BUILD_TARGET': 'all',
                    'GITHUB_EVENT_NAME': 'workflow_dispatch'}
        self.inputs = self.root / 'release-input'
        self.inputs.mkdir()
        self.sources = {}
        for target, artifact in rb.ARTIFACTS.items():
            source = self.root / ('source-' + target)
            source.mkdir()
            self.sources[target] = source
            version = rb.metadata(self.ctx, target, self.repo)['version']
            for name in rb.package_names(target, version):
                filename = 'app-release.apk' if target == 'mobile' else name
                (source / filename).write_bytes(('SYNTHETIC TEST FILE ' + filename).encode())
            if target == 'mobile':
                rb.write_json(source / 'output-metadata.json', {
                    'elements': [{'outputFile': 'app-release.apk', 'versionName': version,
                                  'versionCode': 220000042}],
                })
            rb.stage(source, self.inputs / artifact, target, self.ctx, self.repo)
        self.output = self.root / 'release-bundle'

    def artifact(self, target):
        return self.inputs / rb.ARTIFACTS[target]

    def assemble(self, ctx=None):
        return rb.assemble(self.inputs, self.output, ctx or self.ctx, self.repo)

    def publish(self, gh, ctx=None, env=None):
        return rb.publish(self.output, ctx or self.ctx, gh, self.repo, self.env if env is None else env)

    def test_complete_set_has_eight_packages_one_info_and_one_manifest(self):
        info = self.assemble()
        actual, files = rb.verify_bundle(self.output, self.ctx, self.repo)
        self.assertEqual(info, actual)
        self.assertEqual(len(files), 10)
        self.assertEqual(len((self.output / 'assets/SHA256SUMS').read_text().splitlines()), 9)
        self.assertEqual(len([entry for row in info['artifacts'] for entry in row['files']]), 8)
        self.assertIn('0.1.0-beta.42-linux-amd64.deb', '\n'.join(files))
        self.assertIn('0.1.0-beta.42-linux-x86_64.AppImage', '\n'.join(files))
        self.assertTrue(all(row['buildAttempt'] == 2 for row in info['artifacts']))
        notes = (self.output / 'RELEASE-NOTES.md').read_text()
        for value in ('arm64-v8a', 'Windows x64', 'Linux x64', 'macOS arm64', self.ctx['sourceSha'],
                      'SHA256SUMS', 'BUILD-INFO.json', 'not an atomic transaction', 'not force-moved'):
            self.assertIn(value, notes)
        self.assertEqual(json.loads((self.repo / 'src/desktop/package.json').read_text())['version'], '0.1.0')

    def test_stage_rejects_wrong_agp_version_code_name_or_output(self):
        path = self.sources['mobile'] / 'output-metadata.json'
        original = json.loads(path.read_text())
        for field, value in (('versionCode', 22), ('versionName', '1.0.0'), ('outputFile', '../app.apk')):
            with self.subTest(field=field):
                changed = copy.deepcopy(original)
                changed['elements'][0][field] = value
                rb.write_json(path, changed)
                destination = self.root / ('bad-' + field)
                with self.assertRaisesRegex(ValueError, 'metadata version mismatch'):
                    rb.stage(self.sources['mobile'], destination, 'mobile', self.ctx, self.repo)
                self.assertFalse(destination.exists())
        rb.write_json(path, {'elements': []})
        with self.assertRaisesRegex(ValueError, 'one universal'):
            rb.stage(self.sources['mobile'], self.root / 'bad-empty', 'mobile', self.ctx, self.repo)

    def test_stage_rejects_wrong_format_architecture_version_and_duplicates(self):
        source = self.sources['linux-x64']
        original = source / rb.package_names('linux-x64', '0.1.0-beta.42')[1]
        for bad in ('RikkaMinis-0.1.0-beta.42-linux-x64.deb', 'RikkaMinis-0.1.0-beta.41-linux-amd64.deb'):
            with self.subTest(name=bad):
                original.rename(source / bad)
                with self.assertRaises(ValueError):
                    rb.stage(source, self.root / 'bad', 'linux-x64', self.ctx, self.repo)
                (source / bad).rename(original)
        (source / 'duplicate.deb').write_text('extra')
        with self.assertRaises(ValueError):
            rb.stage(source, self.root / 'bad', 'linux-x64', self.ctx, self.repo)

    def test_stage_ignores_builder_metadata_but_not_missing_or_empty_packages(self):
        source = self.sources['win-x64']
        (source / 'beta.yml').write_text('not published')
        (source / 'installer.exe.blockmap').write_text('not published')
        out = self.root / 'new-stage'
        rb.stage(source, out, 'win-x64', self.ctx, self.repo)
        self.assertEqual(len(list(out.iterdir())), 4)
        package = source / rb.package_names('win-x64', '0.1.0-beta.42')[0]
        package.write_bytes(b'')
        with self.assertRaisesRegex(ValueError, 'Invalid package'):
            rb.stage(source, self.root / 'bad', 'win-x64', self.ctx, self.repo)
        package.unlink()
        with self.assertRaises(ValueError):
            rb.stage(source, self.root / 'bad', 'win-x64', self.ctx, self.repo)

    def test_missing_artifact_or_extra_artifact_fails_before_output(self):
        missing = self.artifact('mobile')
        saved = self.root / 'saved-mobile'
        missing.rename(saved)
        with self.assertRaisesRegex(ValueError, 'exactly four'):
            self.assemble()
        self.assertFalse(self.output.exists())
        saved.rename(missing)
        (self.inputs / 'extra').mkdir()
        with self.assertRaisesRegex(ValueError, 'exactly four'):
            self.assemble()
        self.assertFalse(self.output.exists())

    def test_missing_extra_empty_and_nested_files_fail_before_output(self):
        folder = self.artifact('win-x64')
        target = folder / rb.package_names('win-x64', '0.1.0-beta.42')[0]
        contents = target.read_bytes()
        target.unlink()
        with self.assertRaises(ValueError):
            self.assemble()
        target.write_bytes(b'')
        with self.assertRaises(ValueError):
            self.assemble()
        target.write_bytes(contents)
        extra = folder / 'extra.txt'
        extra.write_text('unexpected')
        with self.assertRaises(ValueError):
            self.assemble()
        extra.unlink()
        extra.mkdir()
        with self.assertRaises(ValueError):
            self.assemble()
        self.assertFalse(self.output.exists())

    def test_package_and_metadata_checksum_tampering_fails(self):
        for name in (rb.APK, rb.METADATA):
            with self.subTest(name=name):
                path = self.artifact('mobile') / name
                original = path.read_bytes()
                path.write_bytes(original + b' ')
                with self.assertRaisesRegex(ValueError, 'Checksum mismatch'):
                    self.assemble()
                path.write_bytes(original)
        self.assertFalse(self.output.exists())

    def test_checksum_rejects_traversal_absolute_backslash_duplicate_and_self(self):
        path = self.artifact('mobile') / rb.SUMS
        original = path.read_text()
        bad_names = ('../outside.apk', '/outside.apk', 'C:\\outside.apk', 'folder/file.apk',
                     'file with space.apk', '..', rb.SUMS, 'unknown.apk')
        for name in bad_names:
            with self.subTest(name=name):
                path.write_text(original + '0' * 64 + '  ' + name + '\n')
                with self.assertRaises(ValueError):
                    self.assemble()
        path.write_text(original + original.splitlines()[0] + '\n')
        with self.assertRaisesRegex(ValueError, 'duplicate'):
            self.assemble()
        path.write_text('')
        with self.assertRaises(ValueError):
            self.assemble()
        path.write_text(original)

    @unittest.skipUnless(hasattr(os, 'symlink'), 'symlinks unavailable')
    def test_symlinked_package_manifest_and_artifact_are_rejected(self):
        folder = self.artifact('mobile')
        for name in (rb.APK, rb.SUMS, rb.METADATA):
            with self.subTest(name=name):
                path = folder / name
                saved = self.root / ('saved-' + name)
                path.rename(saved)
                path.symlink_to(saved)
                with self.assertRaisesRegex(ValueError, 'Unsafe'):
                    self.assemble()
                path.unlink()
                saved.rename(path)
        saved = self.root / 'saved-artifact'
        folder.rename(saved)
        folder.symlink_to(saved, target_is_directory=True)
        with self.assertRaises(ValueError):
            self.assemble()

    def test_wrong_sha_run_repository_version_or_target_is_rejected_even_with_valid_hash(self):
        folder = self.artifact('mobile')
        path = folder / rb.METADATA
        original = json.loads(path.read_text())
        for field, value in (('sourceSha', 'b' * 40), ('runId', '999'), ('runNumber', 43),
                             ('repository', 'other/repo'), ('target', 'win-x64'), ('version', '1.0.0-beta.41'),
                             ('versionCode', 220000041), ('schema', 2)):
            with self.subTest(field=field):
                changed = {**original, field: value}
                rb.write_json(path, changed)
                rb.write_sums(folder)
                with self.assertRaisesRegex(ValueError, 'provenance mismatch'):
                    self.assemble()
        rb.write_json(path, original)
        rb.write_sums(folder)

    def test_prior_successful_attempts_of_same_run_are_reused_and_recorded(self):
        folder = self.artifact('linux-x64')
        path = folder / rb.METADATA
        original = json.loads(path.read_text())
        rb.write_json(path, {**original, 'runAttempt': 1})
        rb.write_sums(folder)
        info = self.assemble()
        self.assertEqual([row['buildAttempt'] for row in info['artifacts']], [2, 2, 1, 2])

    def test_zero_boolean_and_future_attempts_are_rejected(self):
        folder = self.artifact('mobile')
        path = folder / rb.METADATA
        original = json.loads(path.read_text())
        for attempt in (0, True, 3, '1', None):
            with self.subTest(attempt=attempt):
                rb.write_json(path, {**original, 'runAttempt': attempt})
                rb.write_sums(folder)
                with self.assertRaisesRegex(ValueError, 'attempt'):
                    self.assemble()

    def test_cannot_overwrite_staging_or_release_output(self):
        with self.assertRaisesRegex(ValueError, 'already exists'):
            rb.stage(self.sources['mobile'], self.artifact('mobile'), 'mobile', self.ctx, self.repo)
        self.assemble()
        with self.assertRaisesRegex(ValueError, 'already exists'):
            self.assemble()

    def test_bundle_is_reverified_before_any_remote_access(self):
        self.assemble()
        gh = FakeGitHub()
        (self.output / 'assets' / rb.APK).write_bytes(b'tampered')
        with self.assertRaisesRegex(ValueError, 'Checksum mismatch'):
            self.publish(gh)
        self.assertEqual(gh.mutations, [])
        self.assertIsNone(gh.record)

    def test_bundle_rejects_mutated_info_or_notes_even_after_rehash(self):
        self.assemble()
        info_path = self.output / 'assets' / rb.INFO
        original = json.loads(info_path.read_text())
        changed = copy.deepcopy(original)
        changed['artifacts'][1]['files'][0]['sha256'] = '0' * 64
        rb.write_json(info_path, changed)
        rb.write_sums(info_path.parent)
        with self.assertRaisesRegex(ValueError, 'file metadata mismatch'):
            self.publish(FakeGitHub())
        rb.write_json(info_path, original)
        rb.write_sums(info_path.parent)
        (self.output / 'RELEASE-NOTES.md').write_text('not matching')
        with self.assertRaisesRegex(ValueError, 'notes mismatch'):
            self.publish(FakeGitHub())

    def test_publish_requires_main_all_and_allowed_event(self):
        self.assemble()
        for field, value in (('GITHUB_REF', 'refs/heads/feature'), ('RIKKA_BUILD_TARGET', 'mobile'),
                             ('RIKKA_BUILD_TARGET', 'desktop'), ('RIKKA_BUILD_TARGET', ''),
                             ('GITHUB_EVENT_NAME', 'pull_request')):
            with self.subTest(field=field, value=value):
                gh = FakeGitHub()
                with self.assertRaisesRegex(ValueError, 'Only main'):
                    self.publish(gh, env={**self.env, field: value})
                self.assertEqual(gh.mutations, [])
        for event in ('push', 'workflow_dispatch'):
            gh = FakeGitHub()
            self.publish(gh, env={**self.env, 'GITHUB_EVENT_NAME': event})
            self.assertEqual(gh.mutations[-1], ('finish', 42))

    def test_first_publish_and_same_run_retry_are_idempotent(self):
        self.assemble()
        gh = FakeGitHub()
        url = self.publish(gh)
        self.assertTrue(url.endswith('/releases/tag/android-latest'))
        self.assertFalse(gh.record['draft'])
        self.assertEqual(len(gh.record['assets']), 10)
        self.assertEqual(gh.mutations[0], ('create', 'a' * 40))
        uploads = [name for kind, name in gh.mutations if kind == 'upload']
        self.assertEqual(uploads[-3:], [rb.APK, rb.INFO, rb.SUMS])
        self.assertEqual(len(uploads[:7]), 7)
        self.publish(gh)
        self.assertEqual(len(gh.record['assets']), 10)
        self.assertEqual(sum(kind == 'create' for kind, _ in gh.mutations), 1)

    def test_newer_published_metadata_prevents_rollback(self):
        self.assemble()
        gh = FakeGitHub({'id': 1, 'assets': [{'id': 9, 'name': rb.INFO}]})
        gh.data[rb.INFO] = json.dumps({'schema': 1, **self.ctx, 'runNumber': 43}).encode()
        with self.assertRaisesRegex(ValueError, 'roll back'):
            self.publish(gh)
        self.assertEqual(gh.mutations, [])

    def test_newer_partial_desktop_upload_prevents_rollback_without_info(self):
        self.assemble()
        for name in ('RikkaMinis-0.1.0-beta.43-win-x64.exe', 'RikkaMinis-0.1.0-beta.43-linux-amd64.deb',
                     'RikkaMinis-0.1.0-beta.43-linux-x86_64.AppImage', 'RikkaMinis-0.1.0-beta.43-mac-arm64.dmg'):
            with self.subTest(name=name):
                gh = FakeGitHub({'id': 1, 'assets': [{'id': 9, 'name': name}]})
                with self.assertRaisesRegex(ValueError, 'roll back'):
                    self.publish(gh)
                self.assertEqual(gh.mutations, [])

    def test_same_run_conflicting_source_and_unusable_metadata_fail_closed(self):
        self.assemble()
        for changed in ({'sourceSha': 'b' * 40}, {'runId': '777'}, {'schema': 2},
                        {'repository': 'other/repo'}, {'runNumber': '41'}):
            with self.subTest(changed=changed):
                gh = FakeGitHub({'id': 1, 'assets': [{'id': 9, 'name': rb.INFO}]})
                gh.data[rb.INFO] = json.dumps({'schema': 1, **self.ctx, **changed}).encode()
                with self.assertRaises(ValueError):
                    self.publish(gh)
                self.assertEqual(gh.mutations, [])

    def test_only_managed_stale_desktop_assets_are_deleted_after_uploads(self):
        self.assemble()
        old_names = [name for target in rb.FORMATS for name in rb.package_names(target, '0.1.0-beta.41')]
        manual = ['notes.txt', 'custom-installer.exe', 'RikkaMinis-manual.zip']
        gh = FakeGitHub({'id': 1, 'assets': [{'id': i + 1, 'name': name}
                                          for i, name in enumerate(old_names + manual)]})
        self.publish(gh)
        self.assertEqual([name for kind, name in gh.mutations if kind == 'delete'], old_names)
        self.assertTrue(set(manual) <= {row['name'] for row in gh.record['assets']})
        self.assertEqual(len(gh.record['assets']), 13)
        upload_last = max(i for i, (kind, _) in enumerate(gh.mutations) if kind == 'upload')
        delete_first = min(i for i, (kind, _) in enumerate(gh.mutations) if kind == 'delete')
        self.assertLess(upload_last, delete_first)

    def test_interrupted_upload_leaves_old_apk_and_no_false_success_then_can_retry(self):
        self.assemble()
        old_apk = {'id': 3, 'name': rb.APK, 'state': 'uploaded', 'size': 3}
        gh = FakeGitHub({'id': 1, 'assets': [old_apk]})
        gh.data[rb.APK] = b'old'
        gh.fail_on = rb.package_names('mac-arm64', '0.1.0-beta.42')[0]
        with self.assertRaisesRegex(RuntimeError, 'synthetic upload failure'):
            self.publish(gh)
        self.assertEqual(gh.data[rb.APK], b'old')
        self.assertFalse(any(kind in ('finish', 'delete') for kind, _ in gh.mutations))
        gh.fail_on = None
        self.publish(gh)
        self.assertEqual(gh.mutations[-1], ('finish', 42))
        self.assertEqual(len(gh.record['assets']), 10)

    def test_remote_digest_mismatch_does_not_cleanup_or_finish(self):
        self.assemble()
        gh = FakeGitHub()
        gh.corrupt_digest = True
        with self.assertRaisesRegex(ValueError, 'digest missing or mismatch'):
            self.publish(gh)
        self.assertFalse(any(kind in ('finish', 'delete') for kind, _ in gh.mutations))

    def test_missing_remote_digest_cannot_silently_pass_size_only_checks(self):
        self.assemble()
        for mode in ('null', 'absent'):
            with self.subTest(mode=mode):
                gh = FakeGitHub()
                gh.digest_mode = mode
                with self.assertRaisesRegex(ValueError, 'digest missing or mismatch'):
                    self.publish(gh)
                self.assertFalse(any(kind in ('finish', 'delete') for kind, _ in gh.mutations))

    def test_empty_starter_info_can_be_repaired_but_older_run_is_rejected(self):
        self.assemble()
        gh = FakeGitHub()
        gh.leave_starter_on = rb.INFO
        with self.assertRaisesRegex(RuntimeError, 'starter asset creation'):
            self.publish(gh)
        self.assertEqual(next(row for row in gh.record['assets'] if row['name'] == rb.INFO)['state'], 'starter')
        self.assertFalse(any(kind == 'finish' for kind, _ in gh.mutations))
        mutations = list(gh.mutations)
        with self.assertRaisesRegex(ValueError, 'roll back'):
            rb.prevent_rollback(gh.release(), gh, {**self.ctx, 'runNumber': 41})
        self.assertEqual(gh.mutations, mutations)
        gh.leave_starter_on = None
        self.publish(gh)
        self.assertEqual(gh.mutations[-1], ('finish', 42))
        self.assertEqual(json.loads(gh.data[rb.INFO])['runNumber'], 42)

    def test_starter_without_watermark_or_corrupt_uploaded_info_requires_manual_review(self):
        self.assemble()
        for state, size in (('starter', 0), ('uploaded', 7)):
            with self.subTest(state=state):
                gh = FakeGitHub({'id': 1, 'assets': [{'id': 9, 'name': rb.INFO, 'state': state, 'size': size}]})
                gh.data[rb.INFO] = b'broken!'
                with self.assertRaises(ValueError):
                    self.publish(gh)
                self.assertEqual(gh.mutations, [])

    def test_cli_assemble_works_without_site_packages_or_network(self):
        env = {**os.environ, 'GITHUB_REPOSITORY': self.ctx['repository'], 'GITHUB_SHA': self.ctx['sourceSha'],
               'GITHUB_RUN_ID': self.ctx['runId'], 'GITHUB_RUN_NUMBER': '42', 'GITHUB_RUN_ATTEMPT': '2'}
        script = Path(rb.__file__)
        result = subprocess.run([sys.executable, '-S', str(script), 'assemble', '--input', str(self.inputs),
                                 '--output', str(self.output)], env=env, text=True, capture_output=True)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn('8 packages', result.stdout)

    def test_context_validation_and_base_version_validation(self):
        env = {'GITHUB_REPOSITORY': self.ctx['repository'], 'GITHUB_SHA': self.ctx['sourceSha'],
               'GITHUB_RUN_ID': '123456', 'GITHUB_RUN_NUMBER': '42', 'GITHUB_RUN_ATTEMPT': '2'}
        self.assertEqual(rb.context(env), self.ctx)
        for key, value in (('GITHUB_REPOSITORY', '../repo'), ('GITHUB_SHA', 'abc'), ('GITHUB_RUN_ID', '0'),
                           ('GITHUB_RUN_NUMBER', '-1'), ('GITHUB_RUN_ATTEMPT', '0')):
            with self.subTest(key=key):
                with self.assertRaises(ValueError):
                    rb.context({**env, key: value})
        for base in ('0.1.0-beta.1', '01.1.0', '1.0', None):
            with self.subTest(base=base):
                rb.write_json(self.repo / 'src/desktop/package.json', {'version': base})
                with self.assertRaises(ValueError):
                    rb.desktop_version(self.ctx, self.repo)

    def test_github_adapter_uses_current_repo_without_exposing_token_or_moving_tag(self):
        gh = rb.GitHub(self.ctx['repository'])
        with mock.patch('subprocess.run') as run:
            run.return_value = subprocess.CompletedProcess([], 0, stdout=b'{"id":1}', stderr=b'')
            gh.create(self.ctx)
            args, kwargs = run.call_args
            self.assertEqual(args[0][:4], ['gh', 'api', '--method', 'POST'])
            self.assertTrue(json.loads(kwargs['input'])['draft'])
            self.assertEqual(json.loads(kwargs['input'])['target_commitish'], self.ctx['sourceSha'])
            self.assertNotIn('refs/tags', ' '.join(args[0]))
            gh.upload(self.artifact('mobile') / rb.APK)
            self.assertIn('--clobber', run.call_args.args[0])
            self.assertNotIn('GH_TOKEN', ' '.join(run.call_args.args[0]))
        with mock.patch('subprocess.run', return_value=subprocess.CompletedProcess([], 1, stdout=b'',
                                                                                  stderr=b'gh: Not Found (HTTP 404)')):
            self.assertIsNone(gh.release())
        with mock.patch('subprocess.run', return_value=subprocess.CompletedProcess([], 1, stdout=b'',
                                                                                  stderr=b'gh: Forbidden (HTTP 403)')):
            with self.assertRaisesRegex(RuntimeError, 'GET failed'):
                gh.release()


if __name__ == '__main__':
    unittest.main()
