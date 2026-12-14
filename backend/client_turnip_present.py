"""Opt-in asynchronous Turnip presentation (native/turnip-present).

The game's Vulkan loader loads an explicit layer that implements the X11
swapchain: presenting copies the frame on the GPU into cached memory and returns,
and a background thread writes it into the window with MIT-SHM. Without the
option, or for VirGL and Software graphics, nothing here changes the launch.
"""
import hashlib
import json
from pathlib import Path

LAYER = 'VK_LAYER_MEMENTO_turnip_present'
LIBRARY = 'libmemento-turnip-present.so'
BUNDLE = 'turnip-present-bundle.json'
REVISION = 1


def digest(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def prepare(assets, session, requested, renderer):
    if not isinstance(requested, bool):raise ValueError('Invalid faster Turnip presentation option')
    report = {'requested':requested, 'active':False, 'revision':REVISION}
    if not requested:return dict(report, action='disabled')
    if renderer != 'turnip':
        return dict(report, action='unsupported', reason='Applies only to Turnip graphics')
    binary = Path(assets)/LIBRARY
    try:
        manifest = json.loads((Path(assets)/BUNDLE).read_text())
        verified = (manifest.get('format') == 1 and manifest.get('revision') == REVISION and binary.is_file()
                    and not binary.is_symlink() and digest(binary) == manifest.get('sha256'))
    except (OSError, ValueError, AttributeError):
        verified = False
    if not verified:
        # An optional speed-up never blocks a launch; the driver's path stays.
        return dict(report, action='unavailable', reason='Faster Turnip frame delivery is missing from this APK')
    layer = {'file_format_version':'1.0.0', 'layer': {
        'name':LAYER, 'type':'GLOBAL', 'library_path':str(binary),
        'api_version':'1.3.0', 'implementation_version':str(REVISION),
        'description':'Memento asynchronous X11 presentation for Turnip'}}
    directory = Path(session)/'turnip-present'
    directory.mkdir(exist_ok=True)
    (directory/'memento-turnip-present.json').write_text(json.dumps(layer)+'\n')
    return dict(report, active=True, action='layer_enabled', layer_path=str(directory), layer_sha256=manifest['sha256'])


def environment(env, report):
    """Append the layer after any layer already selected (the cold-load observer stays above it)."""
    if not report.get('active'):return env
    paths = [p for p in env.get('VK_LAYER_PATH', '').split(':') if p]
    names = [n for n in env.get('VK_INSTANCE_LAYERS', '').split(':') if n]
    if report['layer_path'] not in paths:paths.append(report['layer_path'])
    if LAYER not in names:names.append(LAYER)
    env['VK_LAYER_PATH'] = ':'.join(paths)
    env['VK_INSTANCE_LAYERS'] = ':'.join(names)
    return env
