import hashlib
import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'backend'))
import client_turnip_present as present
import uo_client_runner as runner


class PresenterOptionTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.assets = self.root / 'assets'
        self.session = self.root / 'session'
        self.assets.mkdir()
        self.session.mkdir()

    def install(self, data=b'layer', **manifest):
        (self.assets / present.LIBRARY).write_bytes(data)
        values = {'format': 1, 'revision': present.REVISION, 'sha256': hashlib.sha256(data).hexdigest()}
        values.update(manifest)
        (self.assets / present.BUNDLE).write_text(json.dumps(values))

    def test_off_by_default_and_only_for_turnip(self):
        self.install()
        self.assertEqual(present.prepare(self.assets, self.session, False, 'turnip')['action'], 'disabled')
        for renderer in ('virgl', 'software'):
            report = present.prepare(self.assets, self.session, True, renderer)
            self.assertFalse(report['active'])
            self.assertEqual(report['action'], 'unsupported')
        self.assertFalse((self.session / 'turnip-present').exists())

    def test_verified_layer_writes_its_manifest(self):
        self.install()
        report = present.prepare(self.assets, self.session, True, 'turnip')
        self.assertTrue(report['active'])
        manifest = json.loads((self.session / 'turnip-present' / 'memento-turnip-present.json').read_text())
        self.assertEqual(manifest['layer']['name'], present.LAYER)
        self.assertEqual(manifest['layer']['library_path'], str(self.assets / present.LIBRARY))
        self.assertEqual(report['layer_path'], str(self.session / 'turnip-present'))

    def test_missing_or_changed_layer_never_blocks_the_launch(self):
        self.assertEqual(present.prepare(self.assets, self.session, True, 'turnip')['action'], 'unavailable')
        self.install(sha256='0' * 64)
        self.assertEqual(present.prepare(self.assets, self.session, True, 'turnip')['action'], 'unavailable')
        self.install(revision=present.REVISION + 1)
        self.assertEqual(present.prepare(self.assets, self.session, True, 'turnip')['action'], 'unavailable')
        (self.assets / present.BUNDLE).write_text('{not json')
        self.assertEqual(present.prepare(self.assets, self.session, True, 'turnip')['action'], 'unavailable')

    def test_option_must_be_boolean(self):
        for value in (0, 1, None, 'true'):
            with self.assertRaisesRegex(ValueError, 'Turnip presentation'):
                present.prepare(self.assets, self.session, value, 'turnip')

    def test_layer_goes_below_the_cold_load_observer(self):
        env = {'VK_LAYER_PATH': '/session/vulkan-trace', 'VK_INSTANCE_LAYERS': 'VK_LAYER_MEMENTO_cold_trace'}
        report = {'active': True, 'layer_path': '/session/turnip-present'}
        present.environment(env, report)
        present.environment(env, report)
        self.assertEqual(env['VK_INSTANCE_LAYERS'], 'VK_LAYER_MEMENTO_cold_trace:' + present.LAYER)
        self.assertEqual(env['VK_LAYER_PATH'], '/session/vulkan-trace:/session/turnip-present')
        alone = present.environment({}, report)
        self.assertEqual(alone, {'VK_LAYER_PATH': '/session/turnip-present', 'VK_INSTANCE_LAYERS': present.LAYER})
        self.assertEqual(present.environment({}, {'active': False}), {})


class RunnerTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        for name in ('SESSION', 'LOGS'):
            path = Path(self.temp.name) / name
            path.mkdir()
            patcher = patch.object(runner, name, path)
            patcher.start()
            self.addCleanup(patcher.stop)
        self.request = {'runtime_backend': runner.RUNTIME_ID, 'mode': 'client', 'renderer': 'turnip', 'resolution': '1280x720',
                        'display_fps': 60, 'audio': False}

    def test_runner_rejects_invalid_values_and_inherited_layers(self):
        with self.assertRaisesRegex(ValueError, 'Turnip presentation'):
            runner.Supervisor(dict(self.request, turnip_present='yes'))
        with patch.dict(runner.os.environ, {'VK_INSTANCE_LAYERS': present.LAYER, 'VK_LAYER_PATH': '/old',
                                           'MEMENTO_TURNIP_PRESENT_DISABLE': '1'}):
            supervisor = runner.Supervisor(dict(self.request, turnip_present=True))
        env = supervisor.client_environment()
        self.assertNotIn('VK_INSTANCE_LAYERS', env)
        self.assertNotIn('MEMENTO_TURNIP_PRESENT_DISABLE', env)

    def test_active_layer_reaches_only_the_game(self):
        supervisor = runner.Supervisor(dict(self.request, turnip_present=True))
        supervisor.status['turnip_present'] = {'active': True, 'layer_path': '/session/turnip-present'}
        env = supervisor.client_environment()
        self.assertEqual(env['VK_INSTANCE_LAYERS'], present.LAYER)
        self.assertNotIn('VK_INSTANCE_LAYERS', supervisor.setup_environment())
        report = json.loads((runner.LOGS / 'client-compatibility.json').read_text())
        self.assertEqual(report['vulkan_layers'], present.LAYER)
        self.assertTrue(report['turnip_present']['active'])


if __name__ == '__main__':
    unittest.main()
