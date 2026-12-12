from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch
import xml.etree.ElementTree as ET
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]/'backend'))
from engine import Engine
import world_accounts

SHIPPED = (Path(__file__).resolve().parent/'fixtures/memento-shipped-accounts.xml').read_bytes()


def account(name, password='AA-BB', level='Player', chars=(), tags=''):
    rows = ''.join('<char index="%d">%d</char>' % (index, serial) for index, serial in chars)
    return ('<account><username>%s</username><newCryptPassword>%s</newCryptPassword><accessLevel>%s</accessLevel>'
            '<flags>0</flags><created>2026-01-01T00:00:00</created><lastLogin>2026-12-01T00:00:00</lastLogin>'
            '<totalGameTime>PT5H</totalGameTime><chars>%s</chars>%s</account>') % (name, password, level, rows, tags)


def accounts(*rows):
    return ('<?xml version="1.0" encoding="utf-8" standalone="yes"?><accounts count="%d">%s</accounts>' % (len(rows), ''.join(rows))).encode()


def parsed(data):
    """{username: (password, access level, [char serials], tag names)} as Memento would load it."""
    result = {}
    for item in ET.fromstring(data).iter('account'):
        result[item.findtext('username')] = (item.findtext('newCryptPassword'), item.findtext('accessLevel'),
                                             [int(c.text) for c in item.iter('char')],
                                             [t.get('name') for t in item.iter('tag')])
    return result


class AccountMergeTests(unittest.TestCase):
    def test_previous_characters_never_reach_the_updated_world(self):
        previous = accounts(account('Admin', 'OLD-ADMIN', 'Owner', [(0, 1)]),
                            account('Avatar', 'AVATAR', 'Player', [(0, 4096), (1, 2)], '<tags><tag name="Shoppe" value="1" /></tags>'))
        merged, summary = world_accounts.merge(previous, SHIPPED)
        result = parsed(merged)
        # Admin keeps the updated world's character with its previous login.
        self.assertEqual(result['Admin'], ('OLD-ADMIN', 'Owner', [1], []))
        # A player account keeps login, access and tags; serials 4096 and 2 would
        # name unrelated mobiles in the updated world, so no character remains.
        self.assertEqual(result['Avatar'], ('AVATAR', 'Player', [], ['Shoppe']))
        self.assertEqual(summary['kept'], 2)
        self.assertEqual(summary['kept_names'], ['Admin', 'Avatar'])
        self.assertEqual(ET.fromstring(merged).get('count'), '2')
        self.assertTrue(merged.startswith(b'<?xml version="1.0" encoding="utf-8"'))

    def test_updated_world_accounts_and_details_are_kept_verbatim(self):
        merged, summary = world_accounts.merge(accounts(account('Avatar')), SHIPPED)
        admin = next(item for item in ET.fromstring(merged).iter('account') if item.findtext('username') == 'Admin')
        shipped = ET.fromstring(SHIPPED).find('account')
        for field in ('newCryptPassword', 'accessLevel', 'flags', 'created', 'lastLogin', 'totalGameTime'):
            self.assertEqual(admin.findtext(field), shipped.findtext(field))
        self.assertEqual(admin.find('addressList/ip').text, '192.168.2.4')
        self.assertEqual(summary['updated_world_accounts'], 1)
        self.assertEqual(summary['accounts'], 2)

    def test_usernames_match_without_case_and_the_last_duplicate_wins_like_memento(self):
        previous = accounts(account('avatar', 'FIRST'), account('AVATAR', 'SECOND'), account('admin', 'MINE', 'Owner'))
        result = parsed(world_accounts.merge(previous, SHIPPED)[0])
        self.assertEqual(sorted(result), ['AVATAR', 'admin'])
        self.assertEqual(result['AVATAR'][0], 'SECOND')
        self.assertEqual(result['admin'], ('MINE', 'Owner', [1], []))

    def test_missing_files_on_either_side(self):
        result = parsed(world_accounts.merge(None, SHIPPED)[0])
        self.assertEqual(result, {'Admin': ('E5-DA-45-BF-74-F6-A7-6E-10-58-50-68-B5-1C-D2-81-60-BD-A0-92', 'Owner', [1], [])})
        result = parsed(world_accounts.merge(accounts(account('Avatar', chars=[(0, 9)])), None)[0])
        self.assertEqual(result, {'Avatar': ('AA-BB', 'Player', [], [])})

    def test_unsafe_or_unreadable_accounts_are_refused(self):
        bomb = b'<?xml version="1.0"?><!DOCTYPE a [<!ENTITY x "xx">]><accounts>&x;</accounts>'
        for data, message in ((bomb, 'document type'), (b'<accounts><account>', 'could not be read'),
                              (b'<players/>', 'accounts> list'), (b' ' * (world_accounts.LIMIT + 1), 'larger than')):
            with self.subTest(message=message), self.assertRaisesRegex(ValueError, message):
                world_accounts.merge(data, SHIPPED)

    def test_merging_again_changes_nothing(self):
        once = world_accounts.merge(accounts(account('Avatar', chars=[(0, 7)])), SHIPPED)[0]
        self.assertEqual(world_accounts.merge(once, SHIPPED)[0], once)


def source(root, world, accounts_xml=SHIPPED, saves=True):
    files = {
        'Source/Tools/compile-world-linux.sh': 'mcs -d:MONO',
        'Source/System/icon.ico': 'icon', 'Source/System/Core.cs': 'core',
        'Source/Scripts/System/Misc/ServerList.cs':
            'public static readonly string Address = MySettings.S_Address;\n'
            'public static readonly bool AutoDetect = MySettings.S_AutoDetect;',
        'Source/Scripts/System/Misc/SocketOptions.cs': 'new IPEndPoint( IPAddress.Any, MySettings.S_Port )',
        'Info/Scripts/Settings.cs': 'namespace Server { public static class MySettings {\n public static bool S_Custom = false;\n } }',
        'Data/System/CFG/Assemblies.cfg': 'System.dll',
        'Backups/source.txt': 'source backup',
    }
    if saves:
        files.update({'Saves/Mobiles/Mobiles.bin': world+' mobiles', 'Saves/Items/Items.bin': world+' items',
                      'Saves/Data/deaths.txt': ''})
    target = root/(world+'.zip')
    with zipfile.ZipFile(target, 'w') as archive:
        for name, content in files.items(): archive.writestr('World/'+name, content)
        if saves and accounts_xml is not None: archive.writestr('World/Saves/Accounts/accounts.xml', accounts_xml)
    return target


class UpdateWorldTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(); self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.engine = Engine(self.root/'work'); self.addCleanup(self.engine.pool.shutdown)
        tools = [patch('engine.shutil.which', return_value='/usr/bin/mcs'), patch.object(self.engine, 'command', side_effect=self.compiler)]
        for tool in tools: tool.start(); self.addCleanup(tool.stop)

    def compiler(self, args, cwd=None, **kwargs):
        for arg in args:
            if arg.startswith('-out:'): Path(arg[5:]).write_bytes(b'compiled')

    def stage(self, world, **options):
        archive = source(self.root, world, **options)
        (self.engine.work/'incoming'/archive.name).write_bytes(archive.read_bytes())
        self.engine.import_server_zip({'file': archive.name})

    def play(self):
        """Install the original world, then change it the way a player would."""
        self.stage('original')
        self.engine.compile_server({})
        saves = self.engine.world/'Saves'
        (saves/'Mobiles/Mobiles.bin').write_text('played mobiles')
        (saves/'Accounts/accounts.xml').write_bytes(accounts(account('Admin', 'MY-ADMIN', 'Owner', [(0, 1)]),
                                                             account('Avatar', 'AVATAR', 'Player', [(0, 4096)])))
        settings = self.engine.world/'Info/Scripts/Settings.cs'
        settings.write_text(settings.read_text().replace('S_Custom = false', 'S_Custom = true'))
        (self.engine.world/'Backups/Automatic').mkdir(parents=True)
        (self.engine.world/'Backups/Automatic/autosave.bin').write_text('server autosave')

    def backup_members(self):
        archives = sorted((self.engine.work/'exports').glob('memento-world-*.zip'))
        with zipfile.ZipFile(archives[-1]) as archive:
            return {name: archive.read(name) for name in archive.namelist() if not name.endswith('/')}

    def test_update_starts_from_the_new_world_and_keeps_accounts_settings_and_backups(self):
        self.play()
        self.stage('updated')
        result = self.engine.update_world({'staged': True})
        world = self.engine.world
        self.assertEqual((world/'Saves/Mobiles/Mobiles.bin').read_text(), 'updated mobiles')
        self.assertEqual((world/'Saves/Items/Items.bin').read_text(), 'updated items')
        self.assertEqual(parsed((world/'Saves/Accounts/accounts.xml').read_bytes()),
                         {'Admin': ('MY-ADMIN', 'Owner', [1], []), 'Avatar': ('AVATAR', 'Player', [], [])})
        self.assertIn('S_Custom = true', (world/'Info/Scripts/Settings.cs').read_text())
        self.assertEqual((world/'Backups/Automatic/autosave.bin').read_text(), 'server autosave')
        self.assertIn('2 previous accounts kept', result['message'])
        self.assertIn('Previous world backup: memento-world-', result['message'])
        # The previous world, characters included, is in the backup taken before the swap.
        members = self.backup_members()
        self.assertEqual(members['Saves/Mobiles/Mobiles.bin'], b'played mobiles')
        self.assertIn(b'4096', members['Saves/Accounts/accounts.xml'])
        metadata = next((self.engine.work/'backups').glob('metadata-memento-world-*.json')).read_text()
        self.assertIn('Before world update', metadata)
        self.assertTrue((world.with_name(world.name+'.previous')/'Saves/Mobiles/Mobiles.bin').is_file())

    def test_without_preserve_the_updated_world_accounts_are_used_unchanged(self):
        self.play()
        self.stage('updated')
        result = self.engine.update_world({'staged': True, 'preserve_accounts': False})
        self.assertEqual((self.engine.world/'Saves/Accounts/accounts.xml').read_bytes(), SHIPPED)
        self.assertIn('Accounts start fresh', result['message'])

    def test_pull_and_compile_still_keeps_the_played_world(self):
        self.play()
        self.stage('updated')
        self.engine.compile_server({})
        self.assertEqual((self.engine.world/'Saves/Mobiles/Mobiles.bin').read_text(), 'played mobiles')
        self.assertIn(b'4096', (self.engine.world/'Saves/Accounts/accounts.xml').read_bytes())

    def test_refusals_leave_the_played_world_untouched(self):
        self.play()
        cases = (({'saves': False}, 'does not include a world save'), ({}, 'Previous world accounts could not be read'))
        for options, message in cases:
            with self.subTest(message=message):
                if 'could not be read' in message:
                    (self.engine.world/'Saves/Accounts/accounts.xml').write_text('<accounts><account>')
                self.stage('updated', **options)
                with self.assertRaisesRegex(ValueError, message): self.engine.update_world({'staged': True})
                self.assertEqual((self.engine.world/'Saves/Mobiles/Mobiles.bin').read_text(), 'played mobiles')
        with self.assertRaisesRegex(ValueError, 'preserve old accounts'):
            self.engine.update_world({'staged': True, 'preserve_accounts': 'yes'})

    def test_first_install_reports_no_previous_world(self):
        self.stage('updated')
        result = self.engine.update_world({'staged': True})
        self.assertIn('No previous world was installed', result['message'])
        self.assertEqual((self.engine.world/'Saves/Accounts/accounts.xml').read_bytes(), SHIPPED)

    def test_online_update_pulls_the_selected_source_only(self):
        with patch.object(self.engine, '_pull_source', return_value={'message': 'ok'}) as pull:
            self.engine.update_world({'source': 'fork', 'ref': 'main', 'preserve_accounts': True, 'extra': 1})
        pull.assert_called_once_with({'source': 'fork', 'ref': 'main'}, {'preserve_accounts': True})

    def test_engine_accepts_the_operation(self):
        with patch.object(self.engine, 'update_world', return_value={'message': 'done'}):
            job = self.engine.submit('update_world', {'staged': True})
        self.assertEqual(job['operation'], 'update_world')


if __name__ == '__main__':
    unittest.main()
