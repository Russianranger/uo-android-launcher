import hashlib
import json
import sys
import tempfile
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'backend'))
import client_presentation


class Process:
    def poll(self):
        return None


class CaptureTimingTests(unittest.TestCase):
    def launch(self, request, manifest_extra=None):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            binary = root / 'x11-frame-bridge'
            binary.write_bytes(b'bridge')
            manifest = {'format': 1, 'dirty_regions': 1, 'capture_on_change': 1,
                        'sha256': hashlib.sha256(b'bridge').hexdigest()}
            manifest.update(manifest_extra or {})
            (root / 'presentation-bundle.json').write_text(json.dumps(manifest))
            spawned = []

            def spawn(args, log):
                spawned.append(args)
                Path(args[1]).touch()
                return Process()

            supervisor = SimpleNamespace(request=dict(request, presentation_mode='native_surface', display_fps=60),
                                         env={'XAUTHORITY': str(root / 'Xauthority')}, spawn=spawn)
            with mock.patch.object(client_presentation, '__file__', str(root / 'client_presentation.py')):
                result = client_presentation.start(supervisor)
            return result, spawned

    def test_capture_follows_changes_by_default(self):
        result, spawned = self.launch({})
        self.assertEqual(result['presentation_active'], 'native_surface')
        self.assertIs(result['capture_on_change_requested'], True)
        self.assertIs(result['capture_on_change'], True)
        self.assertEqual(spawned[0][2:], ['60'])

    def test_fixed_timer_remains_available_for_comparison(self):
        result, spawned = self.launch({'capture_on_change': False})
        self.assertIs(result['capture_on_change'], False)
        self.assertEqual(spawned[0][2:], ['60', '--timer'])

    def test_older_bridge_keeps_its_timer(self):
        result, spawned = self.launch({}, {'capture_on_change': 0})
        self.assertIs(result['capture_on_change'], False)
        self.assertEqual(spawned[0][-1], '--timer')

    def test_standard_display_records_the_choice(self):
        for request, expected in (({}, True), ({'capture_on_change': False}, False)):
            result = client_presentation.start(SimpleNamespace(request=request))
            self.assertEqual(result['presentation_active'], 'rfb')
            self.assertIs(result['capture_on_change_requested'], expected)

    def test_non_boolean_capture_options_are_rejected(self):
        for value in (0, 1, None, 'true', [], {}):
            with self.assertRaisesRegex(ValueError, 'frame capture'):
                client_presentation.start(SimpleNamespace(request={'capture_on_change': value}))


if __name__ == '__main__':
    unittest.main()
