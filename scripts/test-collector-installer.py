"""Exercise installer branches in an isolated filesystem with stubbed OS management.

No system account, live service, or production installation is changed. Real
systemd behavior is exercised separately by test-collector-systemd.py.
"""
import os
from pathlib import Path
import subprocess
import sys
import tempfile

source = Path(sys.argv[1]).read_text()
root = Path(tempfile.mkdtemp(prefix='serverloom-installer-test-'))
stage = root / 'stage'
stage.mkdir()
base = root / 'base'
config = root / 'config'
unit = root / 'unit.service'
fakebin = root / 'bin'
fakebin.mkdir()

def executable(path, text):
    path.write_text(text)
    path.chmod(0o755)

for name in ['getent','usermod','groupadd','useradd','journalctl']:
    executable(fakebin/name, '#!/bin/sh\nexit 0\n')
executable(fakebin/'id', '#!/bin/sh\nprintf 0\n')
# Translate only nonexistent fixture group arguments; preserve real install behavior.
executable(fakebin/'install', '#!/usr/bin/python3\nimport os,sys\na=sys.argv[1:]\nfor flag,value in [("-g",os.getgid()),("-o",os.getuid())]:\n if flag in a:\n  i=a.index(flag);a[i+1]=str(value)\nos.execv("/usr/bin/install",["install"]+a)\n')
executable(fakebin/'systemctl', '#!/bin/sh\nif [ "$1" = --version ]; then echo "systemd ${SYSTEMD_VERSION:-252}"; fi\nif [ "$1" = enable ] && [ "${FAIL_START:-0}" = 1 ]; then exit 1; fi\nexit 0\n')
script = source.replace('case "$stage" in /tmp/serverloom-deploy-*)', 'case "$stage" in "'+str(stage)+'")')
script = script.replace('[ -d /run/systemd/system ]', '[ -d "'+str(root)+'" ]')
script = script.replace('/usr/local/lib/serverloom-collector', str(base)).replace('/etc/serverloom-collector',str(config)).replace('/etc/systemd/system/serverloom-collector.service',str(unit))
script = script.replace('/var/lib/serverloom-collector',str(root/'data'))
(stage/'install.sh').write_text(script)
(stage/'config.json').write_text('{"version":1}')
good = '#!/bin/sh\ncase "$1" in version) printf \'{"version":"0.1.0-alpha.1","protocol":1,"schema":2}\';; query|health) printf \'{"protocol":1,"ok":true,"data":{"lastSample":1}}\';; esac\n'
executable(stage/'collector', good)
env = {**os.environ, 'PATH':str(fakebin)+':'+os.environ['PATH']}

def run(extra=None):
    return subprocess.run(['sh',str(stage/'install.sh'),str(stage),'test'],env={**env,**(extra or {})},text=True,capture_output=True)

r=run()
assert r.returncode == 0, r.stderr
assert (base/'collector').read_text() == good
assert 'NoNewPrivileges=yes' in unit.read_text()
assert 'StateDirectory=serverloom-collector' in unit.read_text()
assert (root/'data').is_dir() and (root/'data').stat().st_mode & 0o777 == 0o700
# Reproduce the reported old-systemd environment: no modern-only directives.
r=run({'SYSTEMD_VERSION':'219'})
assert r.returncode == 0, r.stderr
legacy=unit.read_text()
assert 'RuntimeDirectory=serverloom-collector' in legacy
assert 'ProtectSystem=full' in legacy and 'MemoryLimit=128M' in legacy
for directive in ['StateDirectory=','StateDirectoryMode=','ProtectSystem=strict','ProtectKernelTunables=','ProtectControlGroups=','MemoryMax=','TasksMax=']:
    assert directive not in legacy, directive
# Failure after replacement must restore old executable/config.
old = (base/'collector').read_bytes()
old_config = (config/'config.json').read_bytes()
executable(stage/'collector',good+'# next version\n')
(stage/'config.json').write_text('{"version":1,"budgetMiB":2048}')
r=run({'FAIL_START':'1'})
assert r.returncode != 0
assert (base/'collector').read_bytes() == old
assert (config/'config.json').read_bytes() == old_config
assert 'restored' in r.stderr
print('PASS isolated installer success, hardened unit generation, failed upgrade binary/config rollback')
