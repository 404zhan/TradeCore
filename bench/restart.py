"""Before and after a JVM restart, compare full public JSON snapshots on the test database."""
import json, os, sys, uuid, hashlib, urllib.request
from pathlib import Path

base = 'http://127.0.0.1:'+os.environ.get('PORT','8080')+'/api/'
if sys.argv[1] == 'before':
    for side, qty, price in [('SELL',100,5000),('BUY',25,5000),('BUY',30,4990)]:
        body=json.dumps(dict(side=side,quantity=qty,price=price,type="LIMIT")).encode()
        headers={'Idempotency-Key':str(uuid.uuid4()), 'Trader-Key':str(uuid.uuid4()), 'Content-Type':'application/json'}
        urllib.request.urlopen(urllib.request.Request(base+'AXIS/orders',body,headers)).read()
snapshot=json.load(urllib.request.urlopen(base+'markets'))
result=dict(commands=sum(b["sequence"] for b in snapshot), active=sum(b["active"] for b in snapshot),
            volume=sum(b["volume"] for b in snapshot),
            publicSnapshotSHA256=hashlib.sha256(json.dumps(snapshot,sort_keys=True).encode()).hexdigest())
path=Path('bench/restart.json')
if sys.argv[1]=='before':
    path.write_text(json.dumps(result,indent=2))
else:
    assert result==json.loads(path.read_text())
    result["afterRestartEqual"]=True
    path.write_text(json.dumps(result,indent=2))
print(result)
