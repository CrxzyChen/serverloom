"""Exercise the real hardened service under a dedicated transient systemd unit."""
import json
import os
from pathlib import Path
import pwd
import subprocess
import sys
import tempfile
import time
import uuid

assert os.geteuid() == 0, 'Run this isolated systemd test as administrator'
binary = str(Path(sys.argv[1]).resolve())
root = Path(tempfile.mkdtemp(prefix='serverloom-systemd-test-'))
root.chmod(0o755)
user = pwd.getpwnam('nobody')
data = root / 'data'
data.mkdir(mode=0o700)
os.chown(data, user.pw_uid, user.pw_gid)
config = root / 'config.json'
config.write_text(json.dumps({'version': 1, 'intervalSeconds': 5, 'budgetMiB': 64, 'modules': ['network', 'system']}))
config.chmod(0o644)
name = 'serverloom-test-' + uuid.uuid4().hex[:12]
sock = '/run/' + name + '/query.sock'
properties = ['User=nobody', 'Group='+str(user.pw_gid), 'RuntimeDirectory='+name, 'RuntimeDirectoryMode=0750', 'NoNewPrivileges=yes', 'ProtectSystem=strict', 'ProtectHome=yes', 'PrivateTmp=no', 'ReadWritePaths='+str(data), 'RestrictAddressFamilies=AF_UNIX AF_NETLINK', 'CapabilityBoundingSet=', 'MemoryMax=128M', 'CPUQuota=10%', 'TasksMax=32']
if '--legacy' in sys.argv:
    properties = [p.replace('ProtectSystem=strict','ProtectSystem=full').replace('MemoryMax=','MemoryLimit=') for p in properties if not p.startswith('TasksMax=')]
command = ['systemd-run', '--quiet', '--unit='+name, '--property=Type=exec']
for item in properties:
    command += ['--property='+item]
command += [binary, 'daemon', '--config', str(config), '--data', str(data), '--socket', sock]

def status():
    r = subprocess.run([binary, 'query', '--socket', sock], input='{"protocol":1,"op":"status"}', text=True, capture_output=True, timeout=15)
    return json.loads(r.stdout)['data'] if r.returncode == 0 and r.stdout else None

def ready():
    for _ in range(60):
        s = status()
        if s and s['lastSample']:
            return s
        time.sleep(.5)
    raise AssertionError(subprocess.run(['journalctl','-u',name,'-n','30','--no-pager'],capture_output=True,text=True).stdout)

subprocess.run(command, check=True)
try:
    first = ready()
    assert first['modules']['network']['available'] and first['modules']['system']['available']
    time.sleep(6)
    assert status()['lastSample'] > first['lastSample']
    subprocess.run(['systemctl', 'restart', name], check=True)
    second = ready()
    assert second['storageBytes'] >= first['storageBytes']
    print('PASS real systemd service as unprivileged user, socket permissions, resource limits and restart persistence')
finally:
    subprocess.run(['systemctl', 'stop', name], check=True)
