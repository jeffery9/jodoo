#!/usr/bin/env python3
"""Reproducible ORM/JSON-RPC benchmark comparing jodoo and Odoo 19 on one dynamic model.

Standard library only. Both targets execute the same logical operations on model
`x_benchmark.item` with fields `x_name`, `x_amount`, `x_state` over one persistent
HTTP connection each. Run against live isolated servers; see docs/BENCHMARK.md.
"""
import argparse
import http.client
import json
import statistics
import time
from urllib.parse import urlparse

MODEL = "x_benchmark.item"
FIELDS = ["x_name", "x_amount", "x_state"]


class Target:
    def __init__(self, name, url, cookie=None):
        u = urlparse(url)
        self.name = name
        self.host = u.hostname
        self.port = u.port or (443 if u.scheme == "https" else 80)
        self.path = "/jsonrpc" if name.startswith("jodoo") else "/web/dataset/call_kw"
        self.cookie = cookie
        self.conn = http.client.HTTPConnection(self.host, self.port, timeout=120)

    def body(self, method, args=None, kwargs=None):
        return json.dumps({
            "jsonrpc": "2.0", "method": "call",
            "params": {"model": MODEL, "method": method,
                       "args": args if args is not None else [],
                       "kwargs": kwargs if kwargs is not None else {}}
        }, separators=(",", ":")).encode("utf-8")

    def post(self, path, payload):
        return self.post_raw(path, json.dumps(payload).encode("utf-8"))

    def post_raw(self, path, body):
        headers = {"Content-Type": "application/json"}
        if self.cookie:
            headers["Cookie"] = self.cookie
        self.conn.request("POST", path, body=body, headers=headers)
        resp = self.conn.getresponse()
        raw = resp.read().decode("utf-8")
        set_cookie = resp.getheader("Set-Cookie")
        if resp.status != 200:
            raise RuntimeError(f"{self.name} HTTP {resp.status}: {raw[:300]}")
        data = json.loads(raw)
        if "error" in data:
            raise RuntimeError(f"{self.name} RPC error: {json.dumps(data['error'])[:400]}")
        return data.get("result"), set_cookie

    def authenticate(self, db, user, password):
        result, set_cookie = self.post("/web/session/authenticate", {
            "jsonrpc": "2.0", "method": "call",
            "params": {"db": db, "login": user, "password": password},
        })
        if not result or not result.get("uid"):
            raise RuntimeError(f"{self.name} authentication failed")
        if set_cookie:
            self.cookie = set_cookie.split(";", 1)[0]
        return result.get("server_version")

    def call(self, method, args=None, kwargs=None):
        result, _ = self.post_raw(self.path, self.body(method, args, kwargs))
        return result

    def call_body(self, body):
        return self.post_raw(self.path, body)[0]

    def close(self):
        self.conn.close()


def measure(fn, iterations):
    samples = []
    result = None
    for _ in range(iterations):
        start = time.perf_counter()
        result = fn()
        samples.append((time.perf_counter() - start) * 1000.0)
    ordered = sorted(samples)
    return {
        "iterations": iterations,
        "median_ms": round(statistics.median(ordered), 3),
        "mean_ms": round(statistics.mean(ordered), 3),
        "p95_ms": round(ordered[min(len(ordered) - 1, int(len(ordered) * 0.95))], 3),
        "min_ms": round(ordered[0], 3),
        "max_ms": round(ordered[-1], 3),
        "ops_per_sec": round(1000.0 / statistics.median(ordered), 2),
    }, result


def run(target, rows, iters):
    t = target
    # Reset benchmark rows from previous runs.
    old = t.call("search", [[["x_amount", ">=", 0]]], {"limit": 10000})
    if old:
        t.call("unlink", [old])

    # Seed rows one-by-one to measure single-row create latency.
    seeded = []
    for i in range(rows):
        rid = t.call("create", [{"x_name": f"Bench {i}", "x_amount": i,
                                 "x_state": "open"}])
        seeded.append(rid)
    ids = seeded[:min(100, rows)]
    domain_args = [[["x_amount", ">=", rows // 2]], FIELDS]
    domain_kw = {"limit": 100}

    # Warmup domain evaluation and ORM caches.
    for _ in range(10):
        t.call("search_read", domain_args, domain_kw)

    bodies = {
        "create_single": t.body("create", [{"x_name": "extra", "x_amount": 999999,
                                            "x_state": "open"}]),
        "read_batch_100": t.body("read", [ids, FIELDS]),
        "search_read_limit_100": t.body("search_read", domain_args, domain_kw),
        "search_read_state_open": t.body("search_read",
                                         [[["x_state", "=", "open"]], FIELDS], {"limit": 100}),
        "search_read_point_lookup": t.body("search_read",
                                           [[["x_amount", "=", rows // 2]], FIELDS], {"limit": 100}),
        "search_count": t.body("search_count", [[["x_amount", ">=", rows // 2]]]),
        "write_batch_100": t.body("write", [ids, {"x_state": "done"}]),
    }

    results = {}
    results["create_single"] = measure(
        lambda: t.call_body(bodies["create_single"]), iters)[0]
    # Clean up the extra rows created by the create_single measurement.
    extra = t.call("search", [[["x_amount", "=", 999999]]], {"limit": 10000})
    if extra:
        t.call("unlink", [extra])
    results["read_batch_100"] = measure(
        lambda: t.call_body(bodies["read_batch_100"]), iters)[0]
    results["search_read_limit_100"] = measure(
        lambda: t.call_body(bodies["search_read_limit_100"]), iters)[0]
    results["search_read_state_open"] = measure(
        lambda: t.call_body(bodies["search_read_state_open"]), iters)[0]
    results["search_read_point_lookup"] = measure(
        lambda: t.call_body(bodies["search_read_point_lookup"]), iters)[0]
    results["search_count"] = measure(
        lambda: t.call_body(bodies["search_count"]), iters)[0]
    results["write_batch_100"] = measure(
        lambda: t.call_body(bodies["write_batch_100"]), max(3, iters // 4))[0]
    unlink_samples = []
    for _ in range(max(3, iters // 4)):
        tmp = [t.call("create", [{"x_name": "tmp", "x_amount": 999998,
                                  "x_state": "open"}]) for _ in range(10)]
        start = time.perf_counter()
        t.call("unlink", [tmp])
        unlink_samples.append((time.perf_counter() - start) * 1000.0)
    ordered = sorted(unlink_samples)
    results["unlink_batch_10"] = {
        "iterations": len(ordered),
        "median_ms": round(statistics.median(ordered), 3),
        "mean_ms": round(statistics.mean(ordered), 3),
        "p95_ms": round(ordered[min(len(ordered) - 1, int(len(ordered) * 0.95))], 3),
        "min_ms": round(ordered[0], 3),
        "max_ms": round(ordered[-1], 3),
        "ops_per_sec": round(1000.0 / statistics.median(ordered), 2),
    }
    # Remove benchmark rows so reruns start clean.
    leftover = t.call("search", [[["x_amount", ">=", 0]]], {"limit": 10000})
    if leftover:
        t.call("unlink", [leftover])
    return {"name": t.name, "rows": rows, "operations": results}


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--jodoo-url", default="http://127.0.0.1:8190")
    p.add_argument("--jodoo-jdbc-url", default="http://127.0.0.1:8193")
    p.add_argument("--odoo-url", default="http://127.0.0.1:8191")
    p.add_argument("--odoo-cookie", default="")
    p.add_argument("--odoo-db", default="odoo19bench")
    p.add_argument("--odoo-user", default="admin")
    p.add_argument("--odoo-password", default="admin")
    p.add_argument("--rows", type=int, default=300)
    p.add_argument("--iters", type=int, default=20)
    p.add_argument("--warmup-rounds", type=int, default=0)
    p.add_argument("--rounds", type=int, default=1)
    p.add_argument("--json-out", default="")
    p.add_argument("--targets", default="jodoo-mem,odoo19")
    args = p.parse_args()

    urls = {
        "jodoo-mem": args.jodoo_url,
        "jodoo-jdbc": args.jodoo_jdbc_url,
        "jodoo-postgresql": args.jodoo_jdbc_url,
        "odoo19": args.odoo_url,
    }
    selected = args.targets.split(",")
    out = []
    server_version = None
    for name in selected:
        target = Target(name, urls[name], args.odoo_cookie if name == "odoo19" else None)
        if name == "odoo19" and not target.cookie:
            server_version = target.authenticate(args.odoo_db, args.odoo_user, args.odoo_password)
        try:
            for _ in range(args.warmup_rounds):
                run(target, args.rows, args.iters)
            rounds = [run(target, args.rows, args.iters) for _ in range(max(1, args.rounds))]
            ops = list(rounds[0]["operations"].keys())
            aggregated = {}
            for op in ops:
                stats = [r["operations"][op] for r in rounds]
                med = statistics.median([s["median_ms"] for s in stats])
                aggregated[op] = {
                    "iterations": args.iters * len(stats),
                    "median_ms": round(med, 3),
                    "mean_ms": round(statistics.mean([s["mean_ms"] for s in stats]), 3),
                    "p95_ms": round(statistics.median([s["p95_ms"] for s in stats]), 3),
                    "min_ms": round(min(s["min_ms"] for s in stats), 3),
                    "max_ms": round(max(s["max_ms"] for s in stats), 3),
                    "ops_per_sec": round(1000.0 / med, 2),
                }
            out.append({"name": name, "rows": args.rows, "operations": aggregated})
        finally:
            target.close()
    ops = list(out[0]["operations"].keys())
    print(f"| Operation | " + " | ".join(f"{r['name']} median ms (ops/s)" for r in out) + " |")
    print("| :--- | " + " | ".join(":---" for _ in out) + " |")
    for op in ops:
        cells = []
        for r in out:
            s = r["operations"][op]
            cells.append(f"{s['median_ms']:.3f} ({s['ops_per_sec']:.1f})")
        print(f"| {op} | " + " | ".join(cells) + " |")
    if args.json_out:
        payload = {"odoo_server_version": server_version, "results": out}
        with open(args.json_out, "w", encoding="utf-8") as f:
            json.dump(payload, f, indent=2)
        print("raw samples written to", args.json_out)


if __name__ == "__main__":
    main()
