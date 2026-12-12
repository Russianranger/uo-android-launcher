import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'backend'))
from engine import Engine

# The exact lines a Pixel 9 Pro (Android 16) wrote before 0.2.28.
DENIED = ("Unpacking zlib1g-dev:arm64 (1:1.2.13.dfsg-1+deb12u1) over (1:1.2.13.dfsg-1) ...\n"
          "dpkg: error processing archive /var/cache/apt/archives/zlib1g-dev_1%3a1.2.13.dfsg-1+deb12u1_arm64.deb (--unpack):\n"
          " unable to make backup link of './usr/include/zconf.h' before installing new version: Permission denied\n"
          "dpkg: error: error creating new backup file '/var/lib/dpkg/status-old': Permission denied\n"
          "E: Sub-process /usr/bin/dpkg returned an error code (2)\n")


class PrepareRuntimeTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(); self.addCleanup(self.temp.cleanup)
        self.engine = Engine(Path(self.temp.name)); self.addCleanup(self.engine.pool.shutdown)
        environment = patch.dict('os.environ', {}); environment.start(); self.addCleanup(environment.stop)
        self.calls, self.installed, self.fail = [], False, None

    def which(self, name):
        return '/usr/bin/'+name if self.installed and name in ('mcs', 'mono') else None

    def command(self, args, cwd=None, log='build.log', timeout=1800):
        self.calls.append((list(args), log))
        with (self.engine.work/'logs'/log).open('a') as out: out.write('\n> '+' '.join(args)+'\n')
        if self.fail and args[0] == self.fail[0]:
            with (self.engine.work/'logs'/log).open('a') as out: out.write(self.fail[1])
            raise RuntimeError('Command failed (code 100). Open '+log+' for details.')
        if args[:2] == ['apt-get', 'install']: self.installed = True

    def prepare(self):
        with patch('engine.shutil.which', self.which), patch.object(self.engine, 'command', self.command):
            return self.engine.prepare_runtime({})

    def test_interrupted_packages_are_repaired_before_mono_is_installed(self):
        result = self.prepare()
        commands = [args for args, _ in self.calls]
        self.assertEqual(commands[0], ['dpkg', '--force-confdef', '--force-confold', '--configure', '-a'])
        self.assertEqual(commands[1], ['apt-get', 'update'])
        self.assertEqual(commands[2][:4], ['apt-get', 'install', '-y', '--fix-broken'])
        self.assertEqual(commands[2][-5:], ['mono-devel', 'libgdiplus', 'zlib1g', 'git', 'ca-certificates'])
        self.assertIn('Dpkg::Options::=--force-confold', commands[2])
        self.assertEqual({log for _, log in self.calls}, {'setup.log'})
        self.assertEqual(result['message'], 'Mono compiler installed. Pull and compile Memento next.')
        self.assertEqual(os.environ['DEBIAN_FRONTEND'], 'noninteractive')

    def test_apt_completes_what_dpkg_alone_cannot(self):
        self.fail = ('dpkg', 'dpkg: dependency problems prevent configuration of binfmt-support:\n')
        self.assertEqual(self.prepare()['message'], 'Mono compiler installed. Pull and compile Memento next.')
        self.assertEqual([args[0] for args, _ in self.calls], ['dpkg', 'apt-get', 'apt-get'])

    def test_ready_runtime_does_not_touch_packages(self):
        self.installed = True
        self.assertEqual(self.prepare()['message'], 'Mono compiler and server runtime are ready')
        self.assertEqual(self.calls, [])

    def test_android_hard_link_denial_is_named(self):
        self.fail = ('apt-get', DENIED)
        with self.assertRaises(RuntimeError) as raised: self.prepare()
        self.assertIn('Android denied a hard link', str(raised.exception))
        self.assertFalse(self.installed)

    def test_earlier_denials_do_not_mislabel_a_new_failure(self):
        (self.engine.work/'logs/setup.log').write_text(DENIED)
        self.fail = ('apt-get', 'E: Failed to fetch http://deb.debian.org/debian/pool/main/m/mono  Temporary failure resolving\n')
        with self.assertRaises(RuntimeError) as raised: self.prepare()
        self.assertEqual(str(raised.exception), 'Command failed (code 100). Open setup.log for details.')

    def test_missing_compiler_after_install_is_reported(self):
        with patch('engine.shutil.which', lambda name: None), patch.object(self.engine, 'command', self.command):
            with self.assertRaises(RuntimeError) as raised: self.engine.prepare_runtime({})
        self.assertIn('without the Mono compiler', str(raised.exception))

    def test_running_server_blocks_package_changes(self):
        with patch.object(self.engine, 'running', lambda: True):
            with self.assertRaises(ValueError): self.prepare()
        self.assertEqual(self.calls, [])


if __name__ == '__main__':
    unittest.main()
