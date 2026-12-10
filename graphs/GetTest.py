import math
import random
import time

import matplotlib.pyplot as plt
import numpy as np
import requests
import tqdm

base = "http://localhost:8080"
N = 5000              # requests PER endpoint
WARMUP = 10           # first requests of EACH endpoint are dropped as cold start
IQR_FACTOR = 1.5      # outlier fence: Q3 + IQR_FACTOR * IQR

# the ten carriers the POST script uses: C-01 .. C-10
carrier_ids = [f"C-{c:02d}" for c in range(1, 11)]

endpoints = ["GET /shipments/{ref}",
             "GET /shipments/{ref}/manifest",
             "GET /carriers/{id}/shipments"]

session = requests.Session()   # keep-alive: only the first request pays for the connection

# ---------------------------------------------------------------- discovery (not timed)
# the POST script already filled the database; list every carrier to learn which shipmentRefs exist
refs = []
active_carriers = []
for carrier_id in carrier_ids:
    response = session.get(f"{base}/carriers/{carrier_id}/shipments")
    if response.status_code == 200 and len(response.json()) > 0:
        active_carriers.append(carrier_id)
        for item in response.json():
            refs.append(item["shipmentRef"])
if len(refs) == 0:
    raise SystemExit("No shipments found for C-01..C-10. Run the POST script first.")
print(f"Found {len(refs)} shipments across {len(active_carriers)} carriers\n")

# ---------------------------------------------------------------- measuring
raw_times = {}
raw_statuses = {}
for endpoint in endpoints:
    t = []
    s = []
    for i in tqdm.tqdm(range(N), desc=endpoint):
        if endpoint == "GET /shipments/{ref}":
            start = time.perf_counter()
            response = session.get(f"{base}/shipments/{random.choice(refs)}")
            elapsed = time.perf_counter() - start
        elif endpoint == "GET /shipments/{ref}/manifest":
            start = time.perf_counter()
            response = session.get(f"{base}/shipments/{random.choice(refs)}/manifest")
            elapsed = time.perf_counter() - start
        else:  # GET /carriers/{id}/shipments
            start = time.perf_counter()
            response = session.get(f"{base}/carriers/{random.choice(active_carriers)}/shipments")
            elapsed = time.perf_counter() - start
        t.append(elapsed * 1000)   # milliseconds
        s.append(response.status_code)
    raw_times[endpoint] = np.array(t)
    raw_statuses[endpoint] = np.array(s)

# ---------------------------------------------------------------- cleaning + statistics
flags = {}
print()
for endpoint in endpoints:
    times = raw_times[endpoint]
    statuses = raw_statuses[endpoint]
    index = np.arange(len(times))

    ok = statuses == 200                           # only a 200 counts as a timing
    is_warmup = index < WARMUP                     # 1) cold start: drop the first WARMUP requests
    candidates = ok & ~is_warmup
    is_outlier = np.zeros(len(times), dtype=bool)
    if candidates.sum() >= 4:                      # 2) slow outliers above Q3 + factor * IQR
        q1, q3 = np.percentile(times[candidates], [25, 75])
        is_outlier[candidates] = times[candidates] > q3 + IQR_FACTOR * (q3 - q1)
    kept = candidates & ~is_outlier
    flags[endpoint] = (ok, is_warmup, is_outlier, kept)

    print(f"{endpoint}")
    print(f"  {ok.sum()}/{len(times)} returned 200 {sorted(set(statuses[~ok].tolist())) or ''}"
          f" | cold start dropped: {is_warmup.sum()}, outliers removed: {is_outlier.sum()}, kept: {kept.sum()}")
    if ok.sum() > 0:
        v = times[ok]
        print(f"  all ok: mean={v.mean():.1f} median={np.median(v):.1f} p95={np.percentile(v, 95):.1f} "
              f"p99={np.percentile(v, 99):.1f} max={v.max():.1f} (ms)")
    if kept.sum() > 0:
        v = times[kept]
        print(f"  kept:   mean={v.mean():.1f} median={np.median(v):.1f} p95={np.percentile(v, 95):.1f} "
              f"p99={np.percentile(v, 99):.1f} max={v.max():.1f} (ms)")

# ---------------------------------------------------------------- graph
rows = math.ceil((len(endpoints) + 1) / 2)       # one panel per endpoint + one comparison panel
fig, axes = plt.subplots(rows, 2, figsize=(15, 4 * rows))
axes = axes.flatten()

for n, endpoint in enumerate(endpoints):
    ax = axes[n]
    times = raw_times[endpoint]
    index = np.arange(len(times))
    ok, is_warmup, is_outlier, kept = flags[endpoint]
    ax.plot(index[ok], times[ok], color="lightgrey", linewidth=0.8)
    ax.scatter(index[kept], times[kept], s=14, color="tab:blue", label="kept")
    ax.scatter(index[is_warmup & ok], times[is_warmup & ok], s=22, color="tab:orange", label=f"cold start (first {WARMUP})")
    ax.scatter(index[is_outlier], times[is_outlier], s=40, facecolors="none", edgecolors="tab:red", label="outlier")
    if (~ok).any():
        ax.scatter(index[~ok], times[~ok], marker="x", s=40, color="black", label="not 200")
    if kept.sum() > 0:
        ax.axhline(np.median(times[kept]), color="tab:green", linestyle="--",
                   label=f"median of kept: {np.median(times[kept]):.1f} ms")
    ax.set_title(endpoint)
    ax.set_xlabel("request number")
    ax.set_ylabel("response time (ms)")
    ax.legend(fontsize=8)
    ax.grid(alpha=0.3)

# comparison panel: kept requests of all endpoints side by side
ax = axes[len(endpoints)]
data = []
labels = []
for endpoint in endpoints:
    kept = flags[endpoint][3]
    if kept.sum() > 0:
        data.append(raw_times[endpoint][kept])
        labels.append(endpoint.replace("GET ", ""))
if len(data) > 0:
    ax.boxplot(data)
    ax.set_xticklabels(labels, fontsize=8)
ax.set_ylabel("response time (ms)")
ax.set_title("kept requests, all endpoints")
ax.grid(alpha=0.3)

for n in range(len(endpoints) + 1, len(axes)):
    axes[n].axis("off")                          # unused panel

fig.tight_layout()
fig.savefig("benchmark_get.png", dpi=150)
print("\ngraph written to benchmark_get.png")

plt.show()