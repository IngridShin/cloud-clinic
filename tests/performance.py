"""NF01: 100 simulated doctors, 10 000 slots; 20 workers × 10 validated API queries."""

from smoke import *
import time, statistics, math
from urllib.parse import urlencode

ready = threading.Barrier(20)


def worker(n):
    samples = []
    ready.wait(timeout=15)
    for j in range(10):
        period = "AM" if j % 2 == 0 else "PM"
        q = urlencode(
            {
                "departmentId": "load-dep",
                "from": today(20),
                "to": today(29),
                "campusId": "east",
                "feeMax": 1000,
                "period": period,
                "page": n + 1,
                "size": 20,
            }
        )
        st = time.perf_counter()
        try:
            row = call("/slots?" + q)
            # Slots run 08:00–17:30 local: 4 AM and 6 PM per doctor per day.
            ok = (
                row["total"] == (4000 if period == "AM" else 6000)
                and len(row["items"]) == 20
                and all(
                    x["departmentId"] == "load-dep"
                    and x["campusId"] == "east"
                    and x["period"] == period
                    and x["remaining"] == 3
                    and x["fee"] == 1000
                    for x in row["items"]
                )
            )
        except Exception:
            ok = False
        samples.append((time.perf_counter() - st, ok))
    return samples


with concurrent.futures.ThreadPoolExecutor(max_workers=20) as pool:
    samples = [x for ss in pool.map(worker, range(20)) for x in ss]
lat = sorted(s[0] for s in samples)
fast = sum(ok and sec <= 2 for sec, ok in samples)
correct = sum(ok for _, ok in samples)
print(
    f"NF01 {len(samples)} queries, 20 workers, 100 doctors / 10000 slots: correct={correct}, correct within 2s={fast}, p50={statistics.median(lat):.3f}s, p95={lat[math.ceil(.95*len(lat))-1]:.3f}s, max={lat[-1]:.3f}s",
    flush=True,
)
assert fast >= 190, (fast, correct)
