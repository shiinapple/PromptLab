"""Summarize the raw M6-03 JSON Lines records using nearest-rank percentiles."""
import argparse
from collections import Counter
import gzip
import json
from math import ceil
from pathlib import Path


def percentile(values, probability):
    return sorted(values)[ceil(len(values) * probability) - 1] if values else None


def read_events(path):
    opener = gzip.open if path.suffix == ".gz" else open
    with opener(path, "rt") as source:
        for line in source:
            if line.endswith("\n"):
                yield json.loads(line)


def summarize(events, phase, begins=None, ends=None):
    start = next(e for e in events if e["event"] == "phase_start" and e["phase"] == phase)
    stop = next((e for e in events if e["event"] == "phase_end" and e["phase"] == phase), None)
    begins = start["ts"] if begins is None else begins
    ends = start["ts"] + start["seconds"] if ends is None else ends
    transactions = [
        e for e in events if e["event"] == "transaction" and e["phase"] == phase
        and begins <= e["ts"] < ends
    ]
    successes = [e for e in transactions if e["step"] == "ok"]
    elapsed = [e["elapsed_ms"] for e in successes]
    resources = [e for e in events if e["event"] == "resource" and e["phase"] == phase
                 and begins - 1 <= e["ts"] <= ends + 1]
    cpu = []
    jvm_cores = []
    for before, after in zip(resources, resources[1:]):
        old_cpu, new_cpu = before["host_cpu_ticks"], after["host_cpu_ticks"]
        delta = sum(new_cpu) - sum(old_cpu)
        idle_delta = new_cpu[3] - old_cpu[3]
        if delta > 0:
            cpu.append(100 * (delta - idle_delta) / delta)
        if before["pid"] == after["pid"]:
            usage_delta = after["cgroup_cpu"]["usage_usec"] - before["cgroup_cpu"]["usage_usec"]
            jvm_cores.append(usage_delta / 1_000_000 / (after["ts"] - before["ts"]))
    return {
        "phase": phase,
        "complete": stop is not None,
        "planned_seconds": ends - begins,
        "actual_seconds": stop["actual_seconds"] if stop else None,
        "attempts": len(transactions),
        "ok": len(successes),
        "errors": len(transactions) - len(successes),
        "ok_per_second": len(successes) / (ends - begins) if stop else None,
        "error_percent": 100 * (len(transactions) - len(successes)) / len(transactions) if transactions else None,
        "p50_ms": percentile(elapsed, 0.50),
        "p95_ms": percentile(elapsed, 0.95),
        "error_codes": dict(Counter(
            f'{e["step"]}:{e["status"]}:{e["code"]}' for e in transactions if e["step"] != "ok"
        )),
        "per_client": dict(Counter(e["client"] for e in transactions)),
        "resource_samples": len(resources),
        "peak_host_non_idle_percent": max(cpu, default=None),
        "peak_service_cpu_cores": max(jvm_cores, default=None),
        "minimum_host_available_kib": min((e["host_memory"]["MemAvailable"] for e in resources), default=None),
        "peak_jvm_rss_kib": max((e["process"]["VmRSS"] for e in resources), default=None),
        "peak_cgroup_memory_bytes": max((e["cgroup_memory_bytes"] for e in resources), default=None),
        "minimum_disk_available_bytes": min((e["df_available_bytes"] for e in resources), default=None),
        "sqlite_first_bytes_by_file": [resources[0][key] for key in ("db_bytes", "wal_bytes", "shm_bytes")] if resources else [],
        "sqlite_last_bytes_by_file": [resources[-1][key] for key in ("db_bytes", "wal_bytes", "shm_bytes")] if resources else [],
        "peak_wal_bytes": max((e["wal_bytes"] for e in resources), default=None),
        "backup_counts": sorted({e["backup_count"] for e in resources}),
        "jvm_pids": sorted({e["pid"] for e in resources}),
        "oom_events": [resources[0]["cgroup_memory_events"], resources[-1]["cgroup_memory_events"]] if resources else []
    }


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("data", type=Path)
    args = parser.parse_args()
    events = list(read_events(args.data))
    for start in (e for e in events if e["event"] == "phase_start"):
        print(json.dumps(summarize(events, start["phase"]), ensure_ascii=False))
    for e in events:
        if e["event"] not in {"phase_start", "phase_end", "resource", "transaction"}:
            print(json.dumps(e, ensure_ascii=False))


if __name__ == "__main__":
    main()
