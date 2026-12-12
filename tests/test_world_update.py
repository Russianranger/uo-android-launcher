"""Updating an existing world follows Memento's "Upgrade existing" steps:
keep the previous world, install the release's World, then copy the previous
Info, Saves and Backups into it. Data comes from the release."""
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]/'backend'))
from engine import Engine

PLAYED_ACCOUNTS = (b'<?xml version="1.0" encoding="utf-8" standalone="yes"?><accounts count="1"><account>'
                   b'<username>Avatar</username><newCryptPassword>AVATAR</newCryptPassword><accessLevel>Player</accessLevel>'
                   b'<chars><char index="0">4096</char></chars></account></accounts>')


def release(root, name, settings='', saves=True, data=None):
    """A server source ZIP shaped like a Memento release."""
    files = {
        'Source/Tools/compile-world-linux.sh': 'mcs -d:MONO',
        'Source/System/icon.ico': 'icon', 'Source/System/Core.cs': 'core',
        'Source/Scripts/System/Misc/ServerList.cs':
            'public static readonly string Address = MySettings.S_Address;\n'
            'public static readonly bool AutoDetect = MySettings.S_AutoDetect;',
        'Source/Scripts/System/Misc/SocketOptions.cs': 'new IPEndPoint( IPAddress.Any, MySettings.S_Port )',
        'Info/Scripts/Settings.cs': 'namespace Server { public static class MySettings {\n public static bool S_Custom = false;\n'+settings+' } }',
        'Info/Scripts/Release.cs': name+' info script',
        'Data/System/CFG/Assemblies.cfg': 'System.dll\n# '+name,
        'Backups/release.txt': name+' backup',
    }
    files.update(data or {})
    if saves:
        files.update({'Saves/Mobiles/Mobiles.bin': name+' mobiles', 'Saves/Items/Items.bin': name+' items',
                      'Saves/Accounts/accounts.xml': '<accounts count="1"><account><username>Admin</username></account></accounts>',
                      'Saves/Data/'+name+'.txt': ''})
    target = root/(name+'.zip')
    with zipfile.ZipFile(target, 'w') as archive:
        for path, content in files.items(): archive.writestr('World/'+path, content)
    return target


class WorldUpdateTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(); self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.engine = Engine(self.root/'work'); self.addCleanup(self.engine.pool.shutdown)
        tools = [patch('engine.shutil.which', return_value='/usr/bin/mcs'), patch.object(self.engine, 'command', side_effect=self.compiler)]
        for tool in tools: tool.start(); self.addCleanup(tool.stop)

    def compiler(self, args, cwd=None, **kwargs):
        for arg in args:
            if arg.startswith('-out:'): Path(arg[5:]).write_bytes(b'compiled')

    def stage(self, name, **options):
        archive = release(self.root, name, **options)
        (self.engine.work/'incoming'/archive.name).write_bytes(archive.read_bytes())
        self.engine.import_server_zip({'file': archive.name})

    def play(self):
        """Install the original release, then change the world as a player and admin would."""
        self.stage('original')
        self.engine.compile_server({})
        world = self.engine.world
        (world/'Saves/Mobiles/Mobiles.bin').write_text('played mobiles: characters, pets')
        (world/'Saves/Items/Items.bin').write_text('played items: houses, bank boxes')
        (world/'Saves/Accounts/accounts.xml').write_bytes(PLAYED_ACCOUNTS)
        settings = world/'Info/Scripts/Settings.cs'
        settings.write_text(settings.read_text().replace('S_Custom = false', 'S_Custom = true'))
        (world/'Info/Scripts/MyShard.cs').write_text('custom admin script')
        (world/'Backups/Automatic').mkdir(parents=True)
        (world/'Backups/Automatic/autosave.bin').write_text('server autosave')
        (world/'Data/System/CFG/Assemblies.cfg').write_text('locally edited')
        (world/'Data/local-only.txt').write_text('not part of any release')
        (world/'Data/Files').mkdir()
        (world/'Data/Files/tiledata.mul').write_bytes(b'client assets')
        return {'mobiles': (world/'Saves/Mobiles/Mobiles.bin').read_bytes(), 'items': (world/'Saves/Items/Items.bin').read_bytes()}

    def latest_backup(self):
        archive = sorted((self.engine.work/'exports').glob('memento-world-*.zip'))[-1]
        with zipfile.ZipFile(archive) as backup:
            return {name: backup.read(name) for name in backup.namelist() if not name.endswith('/')}

    def test_update_copies_info_saves_and_backups_into_the_new_world(self):
        played = self.play()
        self.stage('updated', settings=' public static bool S_NewOption = true;\n',
                   data={'Data/GumpBounds.bin': 'new release data', 'Info/Scripts/NewInRelease.cs': 'new in release'})
        result = self.engine.compile_server({})
        world = self.engine.world
        # Saves: the played world exactly, with no files from the release's world.
        self.assertEqual((world/'Saves/Mobiles/Mobiles.bin').read_bytes(), played['mobiles'])
        self.assertEqual((world/'Saves/Items/Items.bin').read_bytes(), played['items'])
        self.assertEqual((world/'Saves/Accounts/accounts.xml').read_bytes(), PLAYED_ACCOUNTS)
        self.assertFalse((world/'Saves/Data/updated.txt').exists())
        # Info: previous settings and scripts win, release files stay, new settings are added.
        settings = (world/'Info/Scripts/Settings.cs').read_text()
        self.assertIn('S_Custom = true', settings); self.assertIn('S_NewOption = true', settings)
        self.assertEqual((world/'Info/Scripts/MyShard.cs').read_text(), 'custom admin script')
        # Copying the previous Info over the release replaces same-named files
        # and leaves files that only the release has.
        self.assertEqual((world/'Info/Scripts/Release.cs').read_text(), 'original info script')
        self.assertEqual((world/'Info/Scripts/NewInRelease.cs').read_text(), 'new in release')
        # Backups: the previous server backups.
        self.assertEqual((world/'Backups/Automatic/autosave.bin').read_text(), 'server autosave')
        self.assertEqual((world/'Backups/release.txt').read_text(), 'original backup')
        # Data: the release's files; client assets stay when no imported client relinks them.
        self.assertEqual((world/'Data/System/CFG/Assemblies.cfg').read_text(), 'System.dll\n# updated')
        self.assertEqual((world/'Data/GumpBounds.bin').read_text(), 'new release data')
        self.assertFalse((world/'Data/local-only.txt').exists())
        self.assertEqual((world/'Data/Files/tiledata.mul').read_bytes(), b'client assets')
        self.assertIn('accounts, characters, items and houses are kept', result['message'])
        self.assertIn('Previous world backup: memento-world-', result['message'])
        # World_Old: the backup taken before the swap, plus the previous deployment.
        backup = self.latest_backup()
        self.assertEqual(backup['Saves/Mobiles/Mobiles.bin'], played['mobiles'])
        self.assertEqual(backup['Info/Scripts/MyShard.cs'], b'custom admin script')
        self.assertIn('Before world update', next((self.engine.work/'backups').glob('metadata-*.json')).read_text())
        self.assertEqual((world.with_name(world.name+'.previous')/'Data/local-only.txt').read_text(), 'not part of any release')

    def test_unchecked_starts_over_in_the_release_world_and_keeps_info_and_backups(self):
        self.play()
        self.stage('updated')
        result = self.engine.compile_server({'preserve_accounts': False})
        world = self.engine.world
        self.assertEqual((world/'Saves/Mobiles/Mobiles.bin').read_text(), 'updated mobiles')
        self.assertIn(b'Admin', (world/'Saves/Accounts/accounts.xml').read_bytes())
        self.assertIn('S_Custom = true', (world/'Info/Scripts/Settings.cs').read_text())
        self.assertEqual((world/'Backups/Automatic/autosave.bin').read_text(), 'server autosave')
        self.assertIn('with the new world from the release', result['message'])
        self.assertEqual(self.latest_backup()['Saves/Accounts/accounts.xml'], PLAYED_ACCOUNTS)

    def test_starting_over_needs_a_release_world_but_updating_does_not(self):
        played = self.play()
        self.stage('updated', saves=False)
        with self.assertRaisesRegex(ValueError, 'no world save to start from'):
            self.engine.compile_server({'preserve_accounts': False})
        self.assertEqual((self.engine.world/'Saves/Mobiles/Mobiles.bin').read_bytes(), played['mobiles'])
        self.engine.compile_server({})
        self.assertEqual((self.engine.world/'Saves/Mobiles/Mobiles.bin').read_bytes(), played['mobiles'])

    def test_first_install_uses_the_release_world(self):
        self.stage('updated')
        result = self.engine.compile_server({})
        self.assertEqual((self.engine.world/'Saves/Mobiles/Mobiles.bin').read_text(), 'updated mobiles')
        self.assertTrue(result['message'].startswith('Memento compiled from imported ZIP'))
        self.assertFalse(list((self.engine.work/'exports').glob('*.zip')))

    def test_pull_passes_the_choice_and_defaults_to_preserving(self):
        with patch.object(self.engine, '_pull_source', return_value={'message': 'ok'}) as pull:
            self.engine.pull_compile({'source': 'fork', 'ref': 'main', 'preserve_accounts': False, 'extra': 1})
            self.engine.pull_compile({'source': 'upstream', 'ref': 'main'})
        self.assertEqual(pull.call_args_list[0].args, ({'source': 'fork', 'ref': 'main'}, False))
        self.assertEqual(pull.call_args_list[1].args, ({'source': 'upstream', 'ref': 'main'}, True))

    def test_choice_must_be_a_boolean(self):
        self.stage('updated')
        for value in ('yes', 1, None):
            with self.subTest(value=value), self.assertRaisesRegex(ValueError, 'preserve old accounts'):
                self.engine.compile_server({'preserve_accounts': value})
        with self.assertRaisesRegex(ValueError, 'Unknown operation'):
            self.engine.submit('update_world', {})


if __name__ == '__main__':
    unittest.main()
