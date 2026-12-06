"""Regression coverage for a save imported onto a newer local server."""
from pathlib import Path
import json
import shutil
import sys
import tempfile
import unittest
from unittest.mock import Mock, patch
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]/'backend'))
from engine import Engine
import realm_sources
import server_settings


FIELD = 'S_AllowTravelToSpecialPlaces'
UPSTREAM = dict(realm_sources.selection({}), revision='436a15765548a48223cf9137094787c923629c71')
ZIP = {'format': 1, 'source': 'zip', 'archive_sha256': 'a'*64}
OLD = ('\ufeffnamespace Server {\r\n public static class MySettings {\r\n'
       '  public static int S_BoneDecay = 123;\r\n'
       '  public static string Title = "Keep } this";\r\n'
       '  public static double Custom = Helpers.Value();\r\n'
       '  // S_AllowTravelToSpecialPlaces is new\r\n }\r\n}').encode()
DEFAULTS = ('namespace Server { public static class MySettings {\n'
            ' public static int S_BoneDecay = 1430;\n'
            ' public static bool S_AllowTravelToSpecialPlaces = false;\n'
            ' public static double Custom = 1.0;\n'
            ' public static double Dynamic = Evaluate();\n} }').encode()


def put(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(data)
    return path


class SaveCompatibilityTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.engine = engine = Engine(Path(temp.name)/'work')
        self.addCleanup(engine.pool.shutdown)
        self.world = world = engine.world
        self.settings = put(world/server_settings.SETTINGS, OLD)
        self.account = put(world/'Saves/Accounts/accounts.xml', b'account')
        self.player = put(world/'Saves/Mobiles/Mobiles.bin', b'character')
        self.custom = put(world/'Info/Scripts/Helpers.cs', b'custom script')
        self.core = put(world/'WorldLinux.exe', b'compiled core')
        put(world/'Data/Files/tiledata.mul', b'map')
        put(world/'Data/System/CFG/Assemblies.cfg', b'System.dll')
        put(world/'Data/Data.bin', b'cache')
        put(world/'Source/Scripts/World.cs', b'requires travel setting')
        self.markers(UPSTREAM)
        self.calls = []
        engine.command = self.check_candidate

    def markers(self, source):
        self.build = put(self.world/'memento-build.json', json.dumps(dict(source, built_at=1)).encode())
        self.marker = put(self.engine.server_source/realm_sources.SOURCE_MARKER, json.dumps(source).encode())
        self.defaults = put(self.engine.server_source/'World'/server_settings.SETTINGS, DEFAULTS)

    def check_candidate(self, args, cwd):
        self.calls.append(args)
        self.assertEqual(args[0], 'mcs')
        self.assertIn('-r:'+str(cwd/'WorldLinux.exe'), args)
        self.assertNotIn('-t:exe', args)
        paths = [cwd/line.strip('"') for line in Path(args[-1][1:]).read_text().splitlines()]
        self.assertIn(cwd/'Source/Scripts/World.cs', paths)
        self.assertIn(cwd/'Info/Scripts/Helpers.cs', paths)
        self.assertNotIn(cwd/server_settings.SETTINGS, paths)
        self.assertEqual((cwd/server_settings.SETTINGS).read_bytes(), OLD)
        candidate, = [path for path in paths if path.name == 'Settings.cs']
        self.assertIn(b'S_AllowTravelToSpecialPlaces = false;', candidate.read_bytes())
        Path(next(arg[5:] for arg in args if arg.startswith('-out:'))).write_bytes(b'checked')

    def check_repair(self):
        data = self.settings.read_bytes()
        self.assertEqual(data.count(b'public static bool S_AllowTravelToSpecialPlaces = false;'), 1)
        self.assertTrue(data.startswith(OLD[:OLD.rindex(b' }')+1]))
        self.assertNotIn(b'\n', data.replace(b'\r\n', b''))
        self.assertNotIn(b'Dynamic', data)
        self.assertEqual(self.core.read_bytes(), b'compiled core')
        self.assertEqual(self.custom.read_bytes(), b'custom script')
        self.assertEqual((self.world/'Data/Data.bin').read_bytes(), b'cache')
        backups = list((self.engine.work/'backups').glob('settings-before-migration-*.txt'))
        self.assertEqual([p.read_bytes() for p in backups], [OLD])
        self.assertEqual(self.defaults.read_bytes(), DEFAULTS)
        self.assertEqual(len(self.calls), 1)
        self.assertFalse(list(self.world.glob('memento-script-check-*')))

    def archive(self, with_info=True):
        path = self.engine.work/'incoming/save.zip'
        with zipfile.ZipFile(path, 'w') as z:
            if with_info:
                z.writestr(server_settings.SETTINGS, OLD)
                z.writestr('Info/Scripts/Helpers.cs', b'custom script')
            z.writestr('Saves/Accounts/accounts.xml', b'imported account')
            z.writestr('Saves/Mobiles/Mobiles.bin', b'imported character')
        return {'file': path.name}

    def test_play_repairs_an_already_imported_save_before_mono_launch_and_only_once(self):
        with patch('engine.socket.socket') as socket, patch('engine.subprocess.Popen') as launch:
            socket.return_value.__enter__.return_value.connect_ex.side_effect = [1, 0]
            launch.return_value.poll.return_value = None
            self.engine.server_start({})
            launch.assert_called_once()
            self.assertEqual(launch.call_args.args[0], ['mono', '--server', 'WorldLinux.exe'])
        self.engine.process = None
        self.check_repair()
        self.assertEqual(self.account.read_bytes(), b'account')
        self.assertEqual(self.player.read_bytes(), b'character')
        self.assertIn(FIELD, (self.engine.work/'logs/control.log').read_text())
        before = self.settings.stat().st_mtime_ns
        self.assertEqual(self.engine.repair_saved_settings(self.world), [])
        self.assertEqual(self.settings.stat().st_mtime_ns, before)
        self.assertEqual(len(self.calls), 1)

    def test_import_repairs_staged_settings_with_matching_zip_and_keeps_original_backup(self):
        self.markers(ZIP)
        self.settings.write_bytes(DEFAULTS)
        result = self.engine.restore_world(self.archive())
        self.check_repair()
        self.assertIn(FIELD, result['message'])
        self.assertEqual(self.account.read_bytes(), b'imported account')
        self.assertEqual(self.player.read_bytes(), b'imported character')
        backup, = (self.engine.work/'exports').glob('*.zip')
        with zipfile.ZipFile(backup) as z:
            self.assertEqual(z.read('Saves/Accounts/accounts.xml'), b'account')
            self.assertEqual(z.read(server_settings.SETTINGS), DEFAULTS)

    def test_saves_only_import_does_not_rewrite_info(self):
        self.engine.restore_world(self.archive(False))
        self.assertEqual(self.settings.read_bytes(), OLD)
        self.assertEqual(self.player.read_bytes(), b'imported character')
        self.assertEqual(self.calls, [])

    def test_no_foreign_staged_source_or_unverified_default_is_used(self):
        for info in [dict(UPSTREAM, revision='b'*40), ZIP, dict(UPSTREAM, repository='https://github.com/other/example.git')]:
            self.marker.write_text(json.dumps(info))
            self.assertEqual(self.engine.repair_saved_settings(self.world), [])
        self.markers(ZIP)
        self.marker.write_text(json.dumps(dict(ZIP, archive_sha256='c'*64)))
        self.assertEqual(self.engine.repair_saved_settings(self.world), [])
        self.marker.unlink()
        self.assertEqual(self.engine.repair_saved_settings(self.world), [])
        self.assertEqual(self.settings.read_bytes(), OLD)
        self.assertEqual(self.calls, [])

    def test_pending_import_can_use_the_previous_source_if_it_matches_the_live_build(self):
        shutil.copytree(self.engine.server_source, self.engine.work/'server-source.previous')
        self.marker.write_text(json.dumps(ZIP))
        self.defaults.write_bytes(DEFAULTS.replace(b'false', b'true'))
        self.assertEqual(self.engine.repair_saved_settings(self.world), [FIELD])
        self.assertIn(b'S_AllowTravelToSpecialPlaces = false;', self.settings.read_bytes())

    def test_existing_choice_and_custom_expression_are_kept(self):
        data = OLD.replace(b'// S_AllowTravelToSpecialPlaces is new', b'public static bool S_AllowTravelToSpecialPlaces = true;')
        self.settings.write_bytes(data)
        self.assertEqual(self.engine.repair_saved_settings(self.world), [])
        self.assertEqual(self.settings.read_bytes(), data)
        self.assertEqual(self.calls, [])

    def test_compiler_rejection_preserves_live_settings_and_prevents_activation(self):
        self.engine.command = Mock(side_effect=RuntimeError('bad script'))
        with self.assertRaisesRegex(ValueError, 'original settings were kept'):
            self.engine.repair_saved_settings(self.world)
        self.assertEqual(self.settings.read_bytes(), OLD)
        self.settings.write_bytes(DEFAULTS)
        with self.assertRaisesRegex(ValueError, 'original settings were kept'):
            self.engine.restore_world(self.archive())
        self.assertEqual(self.settings.read_bytes(), DEFAULTS)
        self.assertEqual(self.account.read_bytes(), b'account')
        self.assertEqual(self.player.read_bytes(), b'character')
        self.assertFalse((self.engine.work/'restore-deployment').exists())
        self.assertFalse(list(self.world.glob('memento-script-check-*')))

    def test_backup_failure_or_unsafe_settings_path_prevents_writes(self):
        with patch('server_settings.write_text', side_effect=OSError('disk full')):
            with self.assertRaisesRegex(OSError, 'disk full'):
                self.engine.repair_saved_settings(self.world)
        self.assertEqual(self.settings.read_bytes(), OLD)
        target = self.settings.rename(self.settings.with_suffix('.original'))
        self.settings.symlink_to(target)
        with self.assertRaisesRegex(ValueError, 'regular file'):
            self.engine.repair_saved_settings(self.world)
        self.assertEqual(target.read_bytes(), OLD)

    def test_older_sources_report_the_specific_compiler_failure_without_other_log_text(self):
        log = self.engine.work/'logs/server.log'
        log.write_text('private ' * 18000 + "CS0117: Line 530: `Server.MySettings' does not contain a definition for `S_AllowTravelToSpecialPlaces'\n")
        self.assertIn(FIELD, self.engine.startup_error())
        self.assertNotIn('private', self.engine.startup_error())
        log.write_text('Something else failed')
        self.assertIn('server.log', self.engine.startup_error())
