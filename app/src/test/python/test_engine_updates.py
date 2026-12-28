import hashlib
import importlib.util
import io
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import Mock, patch
from urllib.request import Request
import zipfile

MODULE = Path(__file__).parents[2] / 'main/python/engine_updates.py'
spec = importlib.util.spec_from_file_location('engine_updates', MODULE)
updates = importlib.util.module_from_spec(spec)
spec.loader.exec_module(updates)


class Response(io.BytesIO):
    def __init__(self, body=b'', url='https://files.pythonhosted.org/packages/test.whl'):
        super().__init__(body)
        self._url = url

    def geturl(self):
        return self._url


def fake_opener(response):
    opener = Mock()
    opener.open.return_value = response
    return opener


class EngineUpdatesTests(unittest.TestCase):
    def wheel(self, unsafe=False):
        data = io.BytesIO()
        with zipfile.ZipFile(data, 'w') as archive:
            archive.writestr('yt_dlp/__init__.py', 'from .version import __version__\n')
            archive.writestr('yt_dlp/version.py', '__version__ = "2026.10.26"\n')
            if unsafe:
                archive.writestr('../outside.py', 'bad')
        return data.getvalue()

    def metadata(self, body, digest=None):
        return ('2026.10.26', {'url': 'https://files.pythonhosted.org/packages/test.whl',
                               'digests': {'sha256': digest or hashlib.sha256(body).hexdigest()}})

    def test_installs_verified_wheel_and_activates_only_in_new_process(self):
        body = self.wheel()
        with tempfile.TemporaryDirectory() as root:
            with patch.object(updates, '_metadata', return_value=self.metadata(body)), \
                    patch.object(updates, 'build_opener', return_value=fake_opener(Response(body))):
                result = json.loads(updates.install(root, '2026.8.19'))
            self.assertTrue(result['ok'])
            self.assertTrue(result['restart'])
            self.assertFalse(result['available'])
            self.assertEqual('2026.10.26', updates._pointer(root))
            code = ('import sys; sys.path.insert(0, sys.argv[1]); import engine_updates; '
                    'engine_updates._bundled_version = lambda: \"2026.8.19\"; engine_updates.activate(sys.argv[2]); import yt_dlp; print(yt_dlp.__version__)')
            result = subprocess.check_output([sys.executable, '-c', code, str(MODULE.parent), root], text=True)
            self.assertEqual('2026.10.26', result.strip())

    def test_bad_digest_does_not_replace_the_working_selection(self):
        body = self.wheel()
        with tempfile.TemporaryDirectory() as root:
            (Path(root) / 'active.json').write_text('{"version":"2026.8.19"}')
            with patch.object(updates, '_metadata', return_value=self.metadata(body, '0' * 64)), \
                    patch.object(updates, 'build_opener', return_value=fake_opener(Response(body))):
                result = json.loads(updates.install(root, '2026.8.19'))
            self.assertFalse(result['ok'])
            self.assertEqual('2026.8.19', updates._pointer(root))
            self.assertFalse((Path(root) / '2026.10.26').exists())
            self.assertFalse(list(Path(root).glob('stage-*')))

    def test_redirect_cannot_downgrade_the_update_to_plain_http(self):
        body = self.wheel()
        response = Response(body, url='http://files.pythonhosted.org/packages/test.whl')
        with tempfile.TemporaryDirectory() as root:
            with patch.object(updates, '_metadata', return_value=self.metadata(body)), \
                    patch.object(updates, 'build_opener', return_value=fake_opener(response)):
                result = json.loads(updates.install(root, '2026.8.19'))
            self.assertFalse(result['ok'])
            self.assertIsNone(updates._pointer(root))

    def test_redirect_handler_blocks_disallowed_targets_before_hop(self):
        wheel_handler = updates._AllowedRedirectHandler(updates._WHEEL_HOSTS)
        request = Request('https://files.pythonhosted.org/packages/test.whl')
        for bad_target in (
            'http://files.pythonhosted.org/packages/test.whl',
            'https://evil.example/packages/test.whl',
            'https://files.pythonhosted.org.evil.example/packages/test.whl',
            'https://files.pythonhosted.org:8443/packages/test.whl',
            'https://pypi.org/pypi/yt-dlp/json',
        ):
            with self.assertRaises(ValueError, msg=bad_target):
                wheel_handler.redirect_request(request, None, 302, 'Found', {}, bad_target)
        redirected = wheel_handler.redirect_request(
            request, None, 302, 'Found', {}, 'https://files.pythonhosted.org/packages/next.whl')
        self.assertEqual('https://files.pythonhosted.org/packages/next.whl', redirected.full_url)

    def test_metadata_uses_redirect_handler_and_rejects_untrusted_redirects(self):
        captured = {}

        def build(handler):
            captured['handler'] = handler
            return fake_opener(Response(b'{}', url='https://evil.example/yt-dlp.json'))

        with patch.object(updates, 'build_opener', side_effect=build):
            result = json.loads(updates.check('/unused', '2026.8.19'))
        self.assertFalse(result['ok'])
        self.assertIsInstance(captured['handler'], updates._AllowedRedirectHandler)
        with self.assertRaises(ValueError):
            captured['handler'].redirect_request(
                Request('https://pypi.org/pypi/yt-dlp/json'), None, 302, 'Found', {}, 'http://pypi.org/pypi/yt-dlp/json')

    def test_archive_traversal_is_rejected(self):
        body = self.wheel(unsafe=True)
        with tempfile.TemporaryDirectory() as root:
            with patch.object(updates, '_metadata', return_value=self.metadata(body)), \
                    patch.object(updates, 'build_opener', return_value=fake_opener(Response(body))):
                result = json.loads(updates.install(root, '2026.8.19'))
            self.assertFalse(result['ok'])
            self.assertIsNone(updates._pointer(root))
            self.assertFalse((Path(root) / 'outside.py').exists())

    def test_unpack_enforces_runtime_size_limit_against_spoofed_header(self):
        with tempfile.TemporaryDirectory() as root:
            wheel_path = Path(root) / 'bomb.whl'
            with zipfile.ZipFile(wheel_path, 'w') as archive:
                archive.writestr('yt_dlp/__init__.py', 'from .version import __version__\n')
                archive.writestr('yt_dlp/version.py', '__version__ = "2026.10.26"\n')
                archive.writestr('yt_dlp/payload.py', 'x = "' + ('a' * 2048) + '"\n')
            target = Path(root) / 'out'
            target.mkdir()
            original_infolist = zipfile.ZipFile.infolist

            def spoof_infolist(self_zip):
                infos = original_infolist(self_zip)
                for info in infos:
                    info.file_size = 1
                return infos

            def oversized_stream(self_zip, info, *args, **kwargs):
                return io.BytesIO(b'a' * 2048)

            with patch.object(updates, '_MAX_EXPANDED', 1024), \
                    patch.object(zipfile.ZipFile, 'infolist', spoof_infolist), \
                    patch.object(zipfile.ZipFile, 'open', oversized_stream):
                with self.assertRaisesRegex(ValueError, 'size limit'):
                    updates._unpack(wheel_path, target, '2026.10.26')

    def test_unpack_rejects_symlinks_backslashes_and_drive_paths(self):
        for name, attr in (
            ('yt_dlp/link.py', (0o120777 << 16)),
            ('yt_dlp\\..\\evil.py', 0),
            ('C:evil.py', 0),
            ('/abs/yt_dlp/evil.py', 0),
        ):
            with tempfile.TemporaryDirectory() as root:
                wheel_path = Path(root) / 'bad.whl'
                with zipfile.ZipFile(wheel_path, 'w') as archive:
                    info = zipfile.ZipInfo(name)
                    info.external_attr = attr
                    archive.writestr(info, 'bad')
                with self.assertRaises(ValueError, msg=name):
                    updates._unpack(wheel_path, Path(root) / 'out', '2026.10.26')

    def test_incompatible_python_release_is_not_offered(self):
        metadata = {'info': {'version': '2026.10.26', 'requires_python': '>=99'}, 'urls': []}
        with patch.object(updates, 'build_opener', return_value=fake_opener(Response(json.dumps(metadata).encode()))):
            result = json.loads(updates.check('/unused', '2026.8.19'))
        self.assertFalse(result['ok'])
        self.assertIn('newer Fetchly build', result['message'])

    def test_bad_pointer_cannot_load_code_outside_the_update_directory(self):
        with tempfile.TemporaryDirectory() as root:
            for bad in ('../../elsewhere', '.', '..', 'not-a-version', '1..2', 123):
                (Path(root) / 'active.json').write_text(json.dumps({'version': bad}))
                self.assertIsNone(updates._pointer(root), msg=bad)

    def test_activate_guards_against_invalid_version_pointer(self):
        with tempfile.TemporaryDirectory() as root:
            active = Path(root) / 'active.json'
            active.write_text('{"version":"bad-version"}')
            with patch.dict(sys.modules), \
                    patch.object(updates, '_pointer', return_value='not-a-pep440-version'):
                sys.modules.pop('yt_dlp', None)
                updates.activate(root)
            self.assertFalse(active.exists())

    def test_metadata_rejects_invalid_versions(self):
        for bad in ('.', '..', 'not-a-version'):
            metadata = {'info': {'version': bad, 'requires_python': ''}, 'urls': []}
            with patch.object(updates, 'build_opener', return_value=fake_opener(Response(json.dumps(metadata).encode()))):
                result = json.loads(updates.check('/unused', '2026.8.19'))
            self.assertFalse(result['ok'], msg=bad)

    def test_missing_or_invalid_current_version_does_not_crash_commands(self):
        body = self.wheel()
        for current in ('missing', 'not-a-version', ''):
            with tempfile.TemporaryDirectory() as root:
                status_result = json.loads(updates.status(root, current))
                self.assertTrue(status_result['ok'], msg=current)
                with patch.object(updates, '_metadata', return_value=self.metadata(body)):
                    check_result = json.loads(updates.check(root, current))
                self.assertTrue(check_result['ok'], msg=current)
                self.assertTrue(check_result['available'], msg=current)
                with patch.object(updates, '_metadata', return_value=self.metadata(body)), \
                        patch.object(updates, 'build_opener', return_value=fake_opener(Response(body))):
                    install_result = json.loads(updates.install(root, current))
                self.assertTrue(install_result['ok'], msg=current)
                self.assertTrue(install_result['restart'], msg=current)
                reset_result = json.loads(updates.reset(root, current))
                self.assertTrue(reset_result['ok'], msg=current)

    def test_install_returns_early_when_version_is_already_staged(self):
        body = self.wheel()
        with tempfile.TemporaryDirectory() as root:
            package = Path(root) / '2026.10.26' / 'yt_dlp'
            package.mkdir(parents=True)
            (package / '__init__.py').write_text('')
            (Path(root) / 'active.json').write_text('{"version":"2026.10.26"}')
            with patch.object(updates, '_metadata', return_value=self.metadata(body)), \
                    patch.object(updates, 'build_opener') as build:
                result = json.loads(updates.install(root, '2026.8.19'))
            self.assertTrue(result['ok'])
            self.assertTrue(result['restart'])
            self.assertFalse(result['available'])
            build.assert_not_called()

    def test_install_restores_backup_on_replace_failure_and_cleans_tmp(self):
        body = self.wheel()
        with tempfile.TemporaryDirectory() as root:
            existing = Path(root) / '2026.10.26' / 'yt_dlp'
            existing.mkdir(parents=True)
            marker = existing / '__init__.py'
            marker.write_text('# existing')
            real_replace = os.replace

            def fail_stage_replace(src, dst):
                if Path(src).name.startswith('stage-') and Path(dst).name == '2026.10.26':
                    raise OSError('simulated replace failure')
                return real_replace(src, dst)

            with patch.object(updates, '_metadata', return_value=self.metadata(body)), \
                    patch.object(updates, 'build_opener', return_value=fake_opener(Response(body))), \
                    patch.object(updates.os, 'replace', side_effect=fail_stage_replace):
                result = json.loads(updates.install(root, '2026.8.19'))
            self.assertFalse(result['ok'])
            self.assertEqual('# existing', marker.read_text())
            self.assertFalse(list(Path(root).glob('stage-*')))
            self.assertFalse(list(Path(root).glob('backup-*')))

    def test_install_cleans_active_json_tmp_when_pointer_replace_fails(self):
        body = self.wheel()
        with tempfile.TemporaryDirectory() as root:
            real_replace = os.replace

            def fail_pointer_replace(src, dst):
                if Path(dst).name == 'active.json':
                    raise OSError('simulated pointer failure')
                return real_replace(src, dst)

            with patch.object(updates, '_metadata', return_value=self.metadata(body)), \
                    patch.object(updates, 'build_opener', return_value=fake_opener(Response(body))), \
                    patch.object(updates.os, 'replace', side_effect=fail_pointer_replace):
                result = json.loads(updates.install(root, '2026.8.19'))
            self.assertFalse(result['ok'])
            self.assertFalse((Path(root) / 'active.json.tmp').exists())

    def test_reset_keeps_package_files_and_requires_restart(self):
        with tempfile.TemporaryDirectory() as root:
            directory = Path(root) / '2026.10.26'
            directory.mkdir()
            (Path(root) / 'active.json').write_text('{"version":"2026.10.26"}')
            result = json.loads(updates.reset(root, '2026.10.26'))
            self.assertTrue(result['restart'])
            self.assertTrue(directory.is_dir())
            self.assertIsNone(updates._pointer(root))

    def test_reset_without_pointer_or_active_override_does_not_require_restart(self):
        with tempfile.TemporaryDirectory() as root:
            result = json.loads(updates.reset(root, '2026.8.19'))
            self.assertTrue(result['ok'])
            self.assertFalse(result['restart'])
            self.assertFalse(result['override'])

    def test_reset_with_imported_override_requires_restart_even_without_pointer(self):
        with tempfile.TemporaryDirectory() as root:
            fake_pkg = Path(root) / '2026.10.26' / 'yt_dlp' / '__init__.py'
            fake_module = Mock(__file__=str(fake_pkg))
            with patch.dict(sys.modules, {'yt_dlp': fake_module}):
                result = json.loads(updates.reset(root, '2026.10.26'))
            self.assertTrue(result['ok'])
            self.assertTrue(result['restart'])
            self.assertFalse(result['override'])

    def test_newer_app_bundle_supersedes_an_old_override(self):
        with tempfile.TemporaryDirectory() as root:
            (Path(root) / 'active.json').write_text('{"version":"2026.8.19"}')
            code = ('import sys; sys.path.insert(0, sys.argv[1]); import engine_updates; '
                    'engine_updates._bundled_version = lambda: "2026.10.26"; '
                    'engine_updates.activate(sys.argv[2])')
            subprocess.check_call([sys.executable, '-c', code, str(MODULE.parent), root])
            self.assertIsNone(updates._pointer(root))

    def test_broken_override_falls_back_to_bundled_engine(self):
        with tempfile.TemporaryDirectory() as root:
            package = Path(root) / '2026.10.26' / 'yt_dlp'
            package.mkdir(parents=True)
            (package / '__init__.py').write_text('raise RuntimeError("broken update")')
            (Path(root) / 'active.json').write_text('{"version":"2026.10.26"}')
            code = ('import sys; sys.path.insert(0, sys.argv[1]); import engine_updates; '
                    'engine_updates._bundled_version = lambda: \"2026.8.19\"; engine_updates.activate(sys.argv[2]); import yt_dlp; '
                    'assert sys.argv[2] not in yt_dlp.__file__')
            subprocess.check_call([sys.executable, '-c', code, str(MODULE.parent), root])
            self.assertIsNone(updates._pointer(root))


if __name__ == '__main__':
    unittest.main()
