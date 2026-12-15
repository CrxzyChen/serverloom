"""Real Linux daemon acceptance. Uses only its own newly-created temporary data."""
import hashlib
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
    assert 'resources.v1' in first['capabilities']
    assert 'resources.history.v1' in first['capabilities']
    assert first['resources']['sampledAt'] == first['lastSample']
    assert 'cpuPercent' not in first['resources']
    # No query client is connected during this interval.
    time.sleep(11)
    second = query('status')['data']
    assert second['lastSample'] > first['lastSample']
    resources = second['resources']
    assert resources['sampledAt'] == second['lastSample']
    assert 0 <= resources['cpuPercent'] <= 100 and 0 <= resources['memoryPercent'] <= 100
    assert any(d['mount'] == '/' and 0 <= d['usedPercent'] <= 100 for d in resources['disks'])
    links = resources.get('network', [])
    assert not any(link['name'] == 'lo' for link in links)
    if links:
        assert any(link.get('rxBytesPerSecond', -1) >= 0 and link.get('txBytesPerSecond', -1) >= 0 for link in links)
    print('PASS fresh CPU, memory, disk and per-interface rates in status')
    catalog = query('catalog')['data']
    assert any(m['name'] == 'system.load1' for m in catalog)
    root_id = 'mount-' + hashlib.sha256(b'/').hexdigest()
    for name, entity in [('system.cpu_percent', 'host'), ('system.memory_percent', 'host'), ('filesystem.used_percent', root_id)]:
        assert any(m['name'] == name and m['entity'] == entity for m in catalog)
        series = query('history', **{'from': first['startedAt']-10, 'to': int(time.time())+1, 'metric': name, 'entity': entity, 'maxPoints': 100})['data']
        assert series['points'] and all(0 <= p['value'] <= 100 and p['coverageSeconds'] == 0 for p in series['points'])
    assert not any(m['entity'].startswith('/') for m in catalog if m['name'] == 'filesystem.used_percent')
    print('PASS committed CPU, memory and per-mount disk histories without raw mount paths')
    # Mirror the exact compact request sent by the desktop. The memory query
    # with two ten-digit timestamps is 128 bytes before any trailing newline.
    memory = {'protocol': 1, 'op': 'history', 'metric': 'system.memory_percent', 'entity': 'host',
              'from': second['lastSample'] - 3600, 'to': second['lastSample'] + 1, 'maxPoints': 300}
    compact = json.dumps(memory, separators=(',', ':'))
    assert len(compact) == 128
    for padding in [0, 1, 127, 128, 383, 384, 385]:
        payload = compact[:-1] + ' ' * padding + '}'
        for ending in ['', '\r\n']:
            proc = subprocess.run([binary, 'query', '--socket', str(sock)], input=payload+ending,
                                  text=True, capture_output=True, timeout=15, check=True)
            reply = json.loads(proc.stdout)
            assert reply['ok'] and reply['data']['points'] and reply['data']['metric'] == memory['metric']
    print('PASS compact memory history, decoder boundary lengths and trailing whitespace')
    nic = next(m['entity'] for m in catalog if m['name'] == 'network.rx_bytes')
    history = query('history', **{'from': first['startedAt']-10, 'to': int(time.time())+1, 'metric': 'network.rx_bytes', 'entity': nic, 'maxPoints': 100})['data']
    assert len(history['points']) >= 3
    assert any(row['value'] is not None for row in history['points'])
    assert not query('unsupported')['ok']
    p.terminate();p.wait(timeout=10)
    assert not sock.exists(), 'graceful shutdown leaves stale socket'
    # Seed independent fixture entities while the temporary service is stopped.
    # Both should report 10 bytes/s, including the final partial output bucket.
    stamp = int(time.time()) // 3600 * 3600 - 7200
    db = sqlite3.connect(data / 'metrics.sqlite')
    with db:
        for entity, resolution, samples in [('fixture-raw',5,1180), ('fixture-minute',60,60)]:
            db.executemany('INSERT INTO points VALUES (?,?,?,?,?,?,?,?,?,?,?)', (
                (resolution,stamp+i*resolution,'network.rx_bytes',entity,'bytes','counter',
                 resolution*10,10,resolution,resolution//5,0) for i in range(samples)
            ))
    db.close()
    # Restart against the same on-disk database, preserving history and counter baseline.
    p = start()
    assert 'cpuPercent' not in query('status')['data']['resources']
    after = query('history', **{'from': first['startedAt']-10, 'to': int(time.time())+1, 'metric': 'network.rx_bytes', 'entity': nic, 'maxPoints': 100})['data']
    assert len(after['points']) >= len(history['points'])
    assert query('status')['data']['version'] == first['version']
    for entity, span, limit, resolution in [('fixture-raw',5900,1000,5), ('fixture-raw',1795,300,5), ('fixture-minute',3600,300,60)]:
        result = query('history', **{'from':stamp,'to':stamp+span,'metric':'network.rx_bytes','entity':entity,'maxPoints':limit})['data']
        points = result['points']
        assert 0 < len(points) <= limit
        assert result['resolutionSeconds'] == resolution and result['coverageSeconds'] == span
        assert sum(point['total'] for point in points) == span*10
        assert points[-1]['time'] <= stamp+span-resolution < points[-1]['time'] + result['stepSeconds']
        print(f"PASS {entity} {span}s, {len(points)}/{limit} points, {span*10} bytes")
finally:
    if p.poll() is None:
        p.terminate();p.wait(timeout=10)
    log.close()

db = sqlite3.connect(data / 'metrics.sqlite')
assert db.execute('pragma integrity_check').fetchone()[0] == 'ok'
assert db.execute('pragma user_version').fetchone()[0] == 2
db.close()
print('PASS real Linux network + system sampling, disconnected client, bounded history, restart persistence, protocol rejection and database integrity')
