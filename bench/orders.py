"""Closed-loop workload on a fresh local exchange. Python 3.10+."""
import concurrent.futures
import http.client
import json
import math
import os
import threading
import time
import uuid

PORT = int(os.getenv("PORT","8080"))
symbols = ["NOVA","ORBT","LUMA","VOLT"]
clients = 16
owners = [str(uuid.uuid4()) for i in range(clients)]
clock = time.perf_counter


def quotes():
    c = http.client.HTTPConnection("127.0.0.1", PORT, timeout=30)
    c.request("GET", "/api/markets")
    return json.load(c.getresponse())


def phase(n):
    barrier = threading.Barrier(clients+1)
    def submit(i):
        c = http.client.HTTPConnection("127.0.0.1", PORT, timeout=15)
        sym = symbols[i%4]
        data = json.dumps(dict(type="LIMIT", side="BUY" if i<8 else "SELL",
                               price=10000, quantity=1))
        samples, errors, fills = [], 0, 0
        barrier.wait()
        for _ in range(n):
            key = str(uuid.uuid4())
            start = clock()
            c.request("POST", "/api/"+sym+"/orders", data, {
                "Content-Type":"application/json","Idempotency-Key":key,"Trader-Key":owners[i]})
            res = c.getresponse()
            receipt = json.load(res)
            if res.status != 200 or receipt["status"] not in ["FILLED","OPEN"]:
                errors += 1
                continue
            fills += len(receipt["fills"])
            samples.append((clock()-start)*1000)
        c.close()
        return samples, errors, fills

    with concurrent.futures.ThreadPoolExecutor(clients) as pool:
        jobs = [pool.submit(submit,i) for i in range(clients)]
        start = clock()
        barrier.wait()
        results = [j.result() for j in jobs]
        elapsed = clock()-start
    times = sorted(t for r in results for t in r[0])
    return dict(success=len(times),errors=sum(r[1] for r in results),
                trades=sum(r[2] for r in results),seconds=round(elapsed,4),
                ordersPerSecond=round(len(times)/elapsed,2),
                **{f"p{p}ms":round(times[math.ceil(len(times)*p/100)-1],3)
                   for p in [50,95,99,100]})


if __name__=="__main__":
    assert all(q["sequence"]==0 for q in quotes()), "Use a fresh database"
    result = dict(clients=clients,symbols=symbols,warmup=phase(125),measured=phase(2500))
    books = [q for q in quotes() if q["symbol"] in symbols]
    result["activeAfter"] = sum(q["active"] for q in books)
    result["volumeAfter"] = sum(q["volume"] for q in books)
    print(result)
    assert result["activeAfter"]==0 and result["volumeAfter"]==21000
    assert result["measured"]["success"]==40000 and result["measured"]["trades"]==20000
    with open("bench/http.json","w") as f:
        json.dump(result,f,indent=2)
