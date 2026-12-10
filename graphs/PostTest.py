import random
import time
import uuid
from datetime import date, timedelta

import matplotlib.pyplot as plt
import numpy as np
import requests
import tqdm

base = "http://localhost:8080"
N = 10000          # number of POSTs
WARMUP = 10        # first requests dropped as cold start
MAX_PARCELS = 5    # each manifest gets 1..MAX_PARCELS parcels
IQR_FACTOR = 1.5   # outlier fence: Q3 + IQR_FACTOR * IQR
CLEANUP = False    # True = DELETE every created shipment at the end

letters = "ABCDEFGHIJ"                      # ten carriers: C-01 .. C-10
warehouses = ["EDI-01", "HAM-1", "BER-2", "MUC-3"]

session = requests.Session()   # keep-alive: only the first request pays for the connection
times = []
statuses = []
refs = []

for i in tqdm.tqdm(range(N), desc="POST Requests"):
    c = random.randrange(len(letters))
    name = f"Carrier{letters[c]}"
    myObj = {
        "manifestNo": f"M-{uuid.uuid4()}",                    # must be unique, else the 2nd POST is a 409
        "carrier": {"carrierId": f"C-{c + 1:02d}",            # one of 10 different ids
                    "name": name,                             # CarrierA .. CarrierJ
                    "contactEmail": f"{name.lower()}@testmail.com"},
        "dispatchDate": (date.today() + timedelta(days=random.randint(1, 60))).isoformat(),
        "originWarehouse": random.choice(warehouses),
        "parcels": [{"tariffCode": f"TRF-{random.randint(1, 500)}",
                     "weightKg": round(random.uniform(0.1, 30.0), 2)}
                    for _ in range(random.randint(1, MAX_PARCELS))]
    }
    start = time.perf_counter()
    response = session.post(f"{base}/dispatch/manifests", json=myObj)
    times.append(time.perf_counter() - start)
    statuses.append(response.status_code)
    if response.status_code == 201:
        refs.append(response.json()["shipmentRef"])

times = np.array(times) * 1000          # milliseconds
statuses = np.array(statuses)
index = np.arange(len(times))

ok = statuses == 201                    # only successful registrations count as timings
is_warmup = index < WARMUP              # 1) cold start: drop the first WARMUP requests
candidates = ok & ~is_warmup
is_outlier = np.zeros(len(times), dtype=bool)
if candidates.sum() >= 4:               # 2) outliers: slow ones above Q3 + factor * IQR
    q1, q3 = np.percentile(times[candidates], [25, 75])
    is_outlier[candidates] = times[candidates] > q3 + IQR_FACTOR * (q3 - q1)
kept = candidates & ~is_outlier

print(f"\n{len(times)} requests: {ok.sum()} created (201), {(~ok).sum()} not 201 {sorted(set(statuses[~ok].tolist()))}")
print(f"cold start dropped: {is_warmup.sum()}, outliers removed: {is_outlier.sum()}, kept: {kept.sum()}")
if ok.sum() > 0:
    t = times[ok]
    print(f"all successful: mean={t.mean():.1f} median={np.median(t):.1f} p95={np.percentile(t, 95):.1f} "
          f"p99={np.percentile(t, 99):.1f} min={t.min():.1f} max={t.max():.1f} (ms)")
if kept.sum() > 0:
    t = times[kept]
    print(f"kept:           mean={t.mean():.1f} median={np.median(t):.1f} p95={np.percentile(t, 95):.1f} "
          f"p99={np.percentile(t, 99):.1f} min={t.min():.1f} max={t.max():.1f} (ms)")

# graph: every request (left), distribution of the kept ones (right)
fig, (ax1, ax2) = plt.subplots(1, 2, figsize=(14, 5), gridspec_kw={"width_ratios": [3, 1]})
ax1.plot(index[ok], times[ok], color="lightgrey", linewidth=0.8)
ax1.scatter(index[kept], times[kept], s=14, color="tab:blue", label="kept")
ax1.scatter(index[is_warmup & ok], times[is_warmup & ok], s=22, color="tab:orange", label=f"cold start (first {WARMUP})")
ax1.scatter(index[is_outlier], times[is_outlier], s=40, facecolors="none", edgecolors="tab:red", label="outlier")
if (~ok).any():
    ax1.scatter(index[~ok], times[~ok], marker="x", s=40, color="black", label="not 201")
if kept.sum() > 0:
    ax1.axhline(np.median(times[kept]), color="tab:green", linestyle="--",
                label=f"median of kept: {np.median(times[kept]):.1f} ms")
ax1.set_xlabel("request number")
ax1.set_ylabel("response time (ms)")
ax1.set_title(f"POST /dispatch/manifests ({len(times)} requests)")
ax1.legend()
ax1.grid(alpha=0.3)

if kept.sum() > 0:
    ax2.hist(times[kept], bins=20, orientation="horizontal", color="tab:blue", alpha=0.8)
    ax2.axhline(np.percentile(times[kept], 95), color="tab:red", linestyle=":",
                label=f"p95: {np.percentile(times[kept], 95):.1f} ms")
    ax2.legend()
ax2.set_xlabel("requests")
ax2.set_title("kept requests")
ax2.grid(alpha=0.3)

fig.tight_layout()
fig.savefig("benchmark.png", dpi=150)
print("graph written to benchmark.png")

if CLEANUP:
    for ref in tqdm.tqdm(refs, desc="DELETE Requests"):
        session.delete(f"{base}/shipments/{ref}")

plt.show()