"""Real Linux daemon acceptance. Uses only its own newly-created temporary data."""
import json
import os
from pathlib import Path
import socket
import sqlite3
import subprocess
import sys
import tempfile
import time

binary = str(Path(sys.argv[1]).resolve())
root = Path(tempfile.mkdtemp(prefix='serverloom-acceptance-'))
config = root / 'config.json'
config.write_text(json.dumps({'version': 1, 'intervalSeconds': 5, 'budgetMiB': 64, 'modules': ['network', 'system']}))
sock = root / 'query.sock'
data = root / 'data'
log = open(root / 'daemon.log', 'ab')

def start():
    p = subprocess.Popen([binary, 'daemon', '--config', str(config), '--data', str(data), '--socket', str(sock)], stdout=log, stderr=log)
    for _ in range(80):
        if p.poll() is not None:
            raise AssertionError((root / 'daemon.log').read_text())
        if sock.exists():
            try:
                if query('status')['data']['lastSample']:
                    return p
            except (OSError, KeyError):
                pass
        time.sleep(.1)
    p.terminate()
    raise AssertionError('startup timeout')

def query(op, **args):
    r = subprocess.run([binary, 'query', '--socket', str(sock)], input=json.dumps({'protocol': 1, 'op': op, **args}), text=True, capture_output=True, timeout=15, check=True)
    return json.loads(r.stdout)

p = start()
try:
    first = query('status')['data']
    subprocess.run([binary, 'health', '--socket', str(sock)], stdout=subprocess.DEVNULL, check=True, timeout=15)
    assert first['modules']['network']['available']
    assert first['modules']['system']['available']
    # No query client is connected during this interval.
    time.sleep(11)
    second = query('status')['data']
    assert second['lastSample'] > first['lastSample']
    catalog = query('catalog')['data']
    assert any(m['name'] == 'system.load1' for m in catalog)
    nic = next(m['entity'] for m in catalog if m['name'] == 'network.rx_bytes')
    history = query('history', **{'from': first['startedAt']-10, 'to': int(time.time())+1, 'metric': 'network.rx_bytes', 'entity': nic, 'maxPoints': 100})['data']
    assert len(history['points']) >= 3
    assert any(row['value'] is not None for row in history['points'])
    assert not query('unsupported')['ok']
    p.terminate();p.wait(timeout=10)
    assert not sock.exists(), 'graceful shutdown leaves stale socket'
    # Restart against the same on-disk database, preserving history and counter baseline.
    p = start()
    after = query('history', **{'from': first['startedAt']-10, 'to': int(time.time())+1, 'metric': 'network.rx_bytes', 'entity': nic, 'maxPoints': 100})['data']
    assert len(after['points']) >= len(history['points'])
    assert query('status')['data']['version'] == first['version']
finally:
    if p.poll() is None:
        p.terminate();p.wait(timeout=10)
    log.close()

db = sqlite3.connect(data / 'metrics.sqlite')
assert db.execute('pragma integrity_check').fetchone()[0] == 'ok'
assert db.execute('pragma user_version').fetchone()[0] == 2
db.close()
print('PASS real Linux network + system sampling, disconnected client, bounded history, restart persistence, protocol rejection and database integrity')
