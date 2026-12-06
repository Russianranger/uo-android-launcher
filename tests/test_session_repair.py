"""Exercise the 0.2.22 repair offline, without any device or superuser commands."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

REPAIR = Path(__file__).resolve().parents[1] / 'scripts/UO-Memento-Backup-Fix.sh'
PKG = 'io.github.russianranger.uomemento.recovery'
CLIENT = 'files/work/client/runtime-fex-v1'
STUBS = (['files/rootfs/' + part for part in ('opt/uo','work','dev','proc','tmp')]
         + [CLIENT + '/' + part for part in ('opt/uo-client','client','dotnet','prefix',
                                              'session','logs','dev','proc','sys','tmp')])


class SessionRepairTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.base = Path(self.tmp.name).resolve()
        self.app = self.base / PKG
        self.bin = self.base / 'bin'
        self.bin.mkdir()
        self.app.mkdir()
        self.shell = os.environ.get('REPAIR_TEST_SH', '/bin/sh')
        (self.bin / 'sh').symlink_to(self.shell)
        for name in ('chmod', 'stat'):
            (self.bin / name).symlink_to(os.environ.get('REPAIR_TEST_TOYBOX') or shutil.which(name))
        # Simulate Android's process check, privilege switch and per-app cwd.
        # PATH contains only these stubs, never a real su or run-as.
        def stub(name, body):
            f = self.bin / name
            f.write_text('#!/bin/sh\nset -eu\n' + body + '\n')
            f.chmod(0o700)
        stub('pidof', '[ "$1" = "$BUSY" ]')
        stub('su', '[ "$1" = -c ] && [ "$ROUTE" = termux ] || exit 23\nexec sh -c "$2"')
        stub('id', 'if [ -n "${AS_APP:-}" ]; then echo ' + str(os.getuid()) +
             '\nelif [ "$ROUTE" = adb ]; then echo 2000\nelse echo 11001\nfi')
        stub('run-as', f'[ "$1" = "{PKG}" ] || exit 27\ncd "$APP"\nexport AS_APP=1\nshift\nexec "$@"')
        self.body = (REPAIR.read_text().replace('/system/bin', str(self.bin))
                     .replace('/data/data/' + PKG, str(self.app)).replace('-ge 10000', '-ge 0'))
        self.marker = self.app / 'files/rootfs/etc/trasc-runtime.json'
        self.marker.parent.mkdir(parents=True)
        self.marker.write_text('{}')
        self.save = self.app / 'files/work/server/Saves/world.bin'
        self.save.parent.mkdir(parents=True)
        self.save.write_bytes(b'retain world')
        self.save.chmod(0o600)

    def run_fix(self, *, busy='', route='adb', ok=True, app=None):
        result = subprocess.run([self.shell, '-s'], input=self.body, text=True, capture_output=True,
                                env={'PATH': str(self.bin), 'BUSY': busy, 'ROUTE': route,
                                     'APP': str(app or self.app)}, timeout=15)
        self.assertEqual(result.returncode == 0, ok, (result.stdout, result.stderr))
        self.assertEqual(self.save.read_bytes(), b'retain world')
        self.assertEqual(self.save.stat().st_mode & 0o777, 0o600)
        if ok:
            self.assertIn('[3/3] VERIFIED', result.stdout)
        return result.stdout + result.stderr

    def block(self, name):
        p = self.app / name
        p.mkdir(parents=True, exist_ok=True)
        p.chmod(0)
        self.addCleanup(p.chmod, 0o700)
        return p

    def test_termux_no_input_or_multiline_support(self):
        # A root wrapper can lose stdin. v1 silently succeeded in this case.
        p = self.block(STUBS[0])
        (self.bin / 'su').write_text(
            '#!/bin/sh\n[ "$1" = -c ] || exit 8\ncase "$2" in *"\n"*) exit 9 ;; esac\n'
            'exec sh -c "$2" </dev/null\n')
        out = self.run_fix(route='termux')
        self.assertIn('Repaired 1 runtime folders', out)
        self.assertEqual(p.stat().st_mode & 0o777, 0o700)

    def test_unconfirmed_or_denied_access_never_reports_success(self):
        p = self.block(STUBS[0])
        for command, expected in [('exit 0','without verification'),
                                  ('echo denied >&2; exit 1','denied'),
                                  ('echo MEMENTO_V2_VERIFIED; exit 14','code 14')]:
            with self.subTest(command=command):
                (self.bin / 'su').write_text('#!/bin/sh\n' + command + '\n')
                out = self.run_fix(route='termux', ok=False)
                self.assertIn('backup repair v2 started', out)
                self.assertIn('STOPPED', out)
                self.assertIn(expected, out)
                self.assertNotIn('[3/3] VERIFIED', out)
                self.assertEqual(p.stat().st_mode & 0o777, 0)

    def test_all_stubs_and_repeat(self):
        stubs = [self.block(n) for n in STUBS]
        unrelated = self.block('files/rootfs/opt/custom')
        self.assertIn('Repaired 15 runtime folders', self.run_fix(route='termux'))
        self.assertTrue(all(p.stat().st_mode & 0o777 == 0o700 for p in stubs))
        self.assertEqual(unrelated.stat().st_mode & 0o777, 0)
        self.assertIn('Repaired 0 runtime folders', self.run_fix())

    def test_stopped_and_owned_folders_only(self):
        stub = self.block(STUBS[0])
        self.run_fix(busy=PKG, ok=False)
        self.run_fix(busy=PKG.replace('recovery','thor'), ok=False)
        self.run_fix(app=self.base, ok=False)
        lock = self.app / 'files/.session-restore-transaction'
        lock.mkdir()
        self.run_fix(ok=False)
        lock.rmdir()
        self.marker.unlink()
        self.run_fix(ok=False)
        self.assertEqual(stub.stat().st_mode & 0o777, 0)

    def test_preflight_rejects_links_and_files_before_chmod(self):
        stub = self.block(STUBS[0])
        client = self.app / CLIENT
        client.mkdir(parents=True)
        opt = client / 'opt'
        outside = self.base / 'external'
        outside.mkdir()
        opt.symlink_to(outside)
        self.run_fix(ok=False)
        opt.unlink()
        opt.mkdir()
        target = opt / 'uo-client'
        target.symlink_to(self.save)
        self.run_fix(ok=False)
        target.unlink()
        target.write_text('ordinary file')
        self.run_fix(ok=False)
        self.assertEqual(stub.stat().st_mode & 0o777, 0)
        self.assertEqual(target.read_text(), 'ordinary file')

    def test_existing_modes_and_nonempty_content(self):
        folder = self.app / STUBS[0]
        folder.mkdir(parents=True)
        retained = folder / 'retained'
        retained.write_text('keep')
        self.block(STUBS[0])
        other = self.app / 'files/rootfs/work'
        other.mkdir()
        other.chmod(0o755)
        self.assertIn('Repaired 1 runtime folders', self.run_fix())
        self.assertEqual(retained.read_text(), 'keep')
        self.assertEqual(other.stat().st_mode & 0o777, 0o755)
