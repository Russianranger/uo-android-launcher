"""Run the app's real Engine.prepare_runtime inside the Realm PRoot guest.

Copied beside engine.py into /opt/uo by scripts/check-realm-packages.sh.
"""
import json
from pathlib import Path
import sys

from engine import Engine

engine = Engine(Path('/work'))
try:
    result = engine.prepare_runtime({})
except Exception as error:  # report every failure to the qualification log
    print(json.dumps({'ok': False, 'error': str(error)}))
    sys.exit(1)
else:
    print(json.dumps({'ok': True, 'result': result}))
finally:
    engine.pool.shutdown()
