#!/usr/bin/env python3
"""student-rag 压测脚本：记录延迟分位、吞吐、错误率与进程 CPU/内存占用。"""
from __future__ import annotations

import argparse
import asyncio
import json
import math
import os
import re
import statistics
import subprocess
import time
import uuid
from pathlib import Path
from collections import Counter

import aiohttp
import psutil
import random

JAVA_PORT = int(os.environ.get("LOADTEST_PORT", "8080"))
BASE = f"http://127.0.0.1:{JAVA_PORT}"
WEB = "http://127.0.0.1:5173"
ENV_FILE = Path(__file__).resolve().parents[1] / ".env"

PORTS = {"java": JAVA_PORT, "python": 50051, "qdrant": 6333, "mysql": 3306}


def env_value(key: str) -> str:
    if key in os.environ:
        return os.environ[key]
    with open(ENV_FILE, encoding="utf-8") as f:
        for line in f:
            if line.startswith(key + "="):
                return line.split("=", 1)[1].split(" #")[0].strip()
    return ""


def pid_for_port(port: int) -> int | None:
    try:
        out = subprocess.check_output(
            ["lsof", "-nP", f"-iTCP:{port}", "-sTCP:LISTEN", "-t"], text=True
        ).strip()
        return int(out.splitlines()[0]) if out else None
    except Exception:
        return None


def pct(sorted_vals: list[float], p: float) -> float:
    if not sorted_vals:
        return 0.0
    idx = (len(sorted_vals) - 1) * p
    lo, hi = math.floor(idx), math.ceil(idx)
    if lo == hi:
        return sorted_vals[lo]
    return sorted_vals[lo] + (sorted_vals[hi] - sorted_vals[lo]) * (idx - lo)


def stats(vals: list[float]) -> dict:
    if not vals:
        return {"count": 0, "avg_ms": 0, "p50_ms": 0, "p90_ms": 0, "p95_ms": 0,
                "p99_ms": 0, "min_ms": 0, "max_ms": 0}
    s = sorted(vals)
    return {
        "count": len(s),
        "avg_ms": round(statistics.fmean(s), 2),
        "p50_ms": round(pct(s, 0.50), 2),
        "p90_ms": round(pct(s, 0.90), 2),
        "p95_ms": round(pct(s, 0.95), 2),
        "p99_ms": round(pct(s, 0.99), 2),
        "min_ms": round(s[0], 2),
        "max_ms": round(s[-1], 2),
    }


def _cpu_total(times) -> float:
    return times.user + times.system


class ResourceMonitor:
    def __init__(self, interval: float = 0.4):
        self.interval = interval
        self.pids = {name: pid_for_port(port) for name, port in PORTS.items()}
        self.samples: dict[str, list[tuple[float, float]]] = {k: [] for k in self.pids}
        self.sys_cpu: list[float] = []
        self.sys_mem: list[float] = []
        self._stop = asyncio.Event()
        self._task: asyncio.Task | None = None
        self.cores = psutil.cpu_count(logical=True) or 1
        self.total_mem_mb = psutil.virtual_memory().total / 1024 / 1024
        self.t0 = 0.0
        self.proc_cpu0: dict[str, float] = {}
        t = psutil.cpu_times()
        self.sys_cpu0 = t.user + t.system
        self.proc_prev: dict[str, float] = {}
        self.sys_prev = self.sys_cpu0
        self.prev_ts = time.perf_counter()
        for name, pid in self.pids.items():
            if pid:
                try:
                    c = _cpu_total(psutil.Process(pid).cpu_times())
                    self.proc_cpu0[name] = c
                    self.proc_prev[name] = c
                except Exception:
                    pass

    async def start(self):
        self.t0 = time.perf_counter()
        self.prev_ts = self.t0
        self._task = asyncio.create_task(self._run())

    async def stop(self):
        self._stop.set()
        if self._task:
            await self._task

    async def _run(self):
        while not self._stop.is_set():
            try:
                await asyncio.wait_for(self._stop.wait(), timeout=self.interval)
            except asyncio.TimeoutError:
                pass
            now = time.perf_counter()
            dt = max(now - self.prev_ts, 1e-6)
            self.prev_ts = now
            _t = psutil.cpu_times()
            sys_now = _t.user + _t.system
            self.sys_cpu.append((sys_now - self.sys_prev) / dt / self.cores * 100)
            self.sys_prev = sys_now
            self.sys_mem.append(psutil.virtual_memory().percent)
            for name, pid in self.pids.items():
                if not pid:
                    continue
                try:
                    p = psutil.Process(pid)
                    c = _cpu_total(p.cpu_times())
                    inst = (c - self.proc_prev.get(name, c)) / dt * 100
                    self.proc_prev[name] = c
                    rss = p.memory_info().rss / 1024 / 1024
                    self.samples[name].append((inst, rss))
                except Exception:
                    pass
            if self._stop.is_set():
                break

    def summary(self) -> dict:
        elapsed = max(time.perf_counter() - self.t0, 1e-6)
        _t = psutil.cpu_times()
        sys_now = _t.user + _t.system
        out = {
            "logical_cores": self.cores,
            "total_memory_mb": round(self.total_mem_mb, 1),
            "pids": self.pids,
            "system_cpu_pct_avg": round((sys_now - self.sys_cpu0) / elapsed / self.cores * 100, 2),
            "system_cpu_pct_max": round(max(self.sys_cpu), 2) if self.sys_cpu else 0,
            "system_mem_pct_avg": round(statistics.fmean(self.sys_mem), 2) if self.sys_mem else 0,
            "system_mem_pct_max": round(max(self.sys_mem), 2) if self.sys_mem else 0,
            "processes": {},
        }
        for name, samples in self.samples.items():
            if not samples:
                continue
            pid = self.pids[name]
            try:
                c_end = _cpu_total(psutil.Process(pid).cpu_times())
            except Exception:
                c_end = self.proc_cpu0.get(name, 0)
            avg_core = (c_end - self.proc_cpu0.get(name, c_end)) / elapsed * 100
            inst = [c for c, _ in samples]
            rss = [r for _, r in samples]
            out["processes"][name] = {
                "pid": pid,
                "cpu_core_pct_avg": round(max(avg_core, 0), 2),
                "cpu_core_pct_max": round(max(inst), 2),
                "cpu_machine_pct_avg": round(max(avg_core, 0) / self.cores, 2),
                "cpu_machine_pct_max": round(max(inst) / self.cores, 2),
                "rss_mb_avg": round(statistics.fmean(rss), 1),
                "rss_mb_max": round(max(rss), 1),
                "rss_mb_min": round(min(rss), 1),
            }
        return out


def parse_sse(raw: str) -> tuple[list[str], list[dict]]:
    events, payloads = [], []
    for block in raw.split("\n\n"):
        ev, data = None, None
        for line in block.splitlines():
            if line.startswith("event:"):
                ev = line[6:].strip()
            elif line.startswith("data:"):
                data = line[5:].strip()
        if ev:
            events.append(ev)
            if data:
                try:
                    payloads.append({"event": ev, "data": json.loads(data)})
                except Exception:
                    payloads.append({"event": ev, "data": data})
    return events, payloads


async def run_test(args) -> dict:
    # 多个虚拟用户可复用同一个账号的 JWT，不在每个线程里重新登录。
    raw = os.environ.get("LOADTEST_ACCOUNTS")
    accounts = json.loads(raw) if raw else [{
        "username": env_value("P08_ADMIN_USERNAME") or "admin",
        "password": env_value("P08_ADMIN_PASSWORD"),
    }]
    if not accounts:
        raise ValueError("缺少测试账号")
    login = accounts[0]
    if args.scenario == "rest_mix" and len(accounts) > 1:
        # 登录流量单独使用最后一个账号，防止主动顶掉只读请求的会话。
        login = accounts.pop()
    tokens = []
    async with aiohttp.ClientSession() as s:
        for account in accounts:
            async with s.post(f"{BASE}/api/auth/login", json=account) as r:
                r.raise_for_status()
                tokens.append((await r.json())["data"]["token"])

    def auth(idx):
        return {"Authorization": f"Bearer {tokens[idx % len(tokens)]}"}

    session_ids = []
    if args.scenario.startswith("chat"):
        async with aiohttp.ClientSession() as s:
            for i in range(max(args.concurrency, 1)):
                async with s.post(f"{BASE}/api/sessions", json={}, headers=auth(i)) as r:
                    r.raise_for_status()
                    session_ids.append(str((await r.json())["data"]["sessionId"]))

    monitor = ResourceMonitor()
    await monitor.start()

    latencies: list[float] = []
    ttfts: list[float] = []
    first_contents: list[float] = []
    errors: list[str] = []
    details = Counter()
    status_codes = Counter()
    endpoint_latency: dict[str, list[float]] = {}
    lock = asyncio.Lock()
    dispatched = {"n": 0}
    start = time.perf_counter()

    endpoints = [
        ("GET", "/api/health", 0.20),
        ("GET", "/api/auth/me", 0.25),
        ("GET", "/api/sessions/window?size=40", 0.25),
        ("GET", "/api/chat/quota", 0.20),
        ("POST", "/api/auth/login", 0.10),
    ]

    if args.scenario == "session_window":
        endpoints = [("GET", "/api/sessions/window?size=40", 1.0)]
    elif args.scenario == "session_offset":
        endpoints = [("GET", "/api/sessions?page=1&size=40", 1.0)]

    questions = {
        "chat_refusal": "今天天气怎么样？",
        "chat_retrieval": "转专业什么时候办理？",
        "chat_llm": "本科生转专业需要满足哪些条件？",
    }
    question = questions.get(args.scenario, questions["chat_llm"])

    async def one_request(s: aiohttp.ClientSession, idx: int):
        t0 = time.perf_counter()
        err = None
        ep_name = args.scenario
        try:
            if not args.scenario.startswith("chat"):
                r = random.random()
                acc = 0.0
                method, path, weight = endpoints[-1]
                for m, p, w in endpoints:
                    acc += w
                    if r <= acc:
                        method, path, weight = m, p, w
                        break
                ep_name = f"{method} {path.split('?')[0]}"
                if path == "/api/auth/login":
                    async with s.post(BASE + path, json=login) as resp:
                        result = await resp.json()
                        if len(tokens) == 1 and login is accounts[0] and resp.status == 200:
                            tokens[0] = result["data"]["token"]
                        status = resp.status
                elif method == "GET":
                    async with s.get(BASE + path, headers=auth(idx)) as resp:
                        await resp.read()
                        status = resp.status
                else:
                    async with s.post(BASE + path, json={}) as resp:
                        await resp.read()
                        status = resp.status
                if status >= 400:
                    err = f"HTTP {status}"
                details[f"{ep_name}:{status}"] += 1
            else:
                sid = session_ids[idx % len(session_ids)]
                trace = f"lt-{args.scenario}-{uuid.uuid4().hex[:16]}"
                payload = {"sessionId": sid, "question": question}
                sse_headers = {**auth(idx), "Accept": "text/event-stream", "X-Trace-Id": trace}
                async with s.post(
                    f"{BASE}/api/chat", json=payload, headers=sse_headers,
                    timeout=aiohttp.ClientTimeout(total=args.timeout),
                ) as resp:
                    status = resp.status
                    if status != 200:
                        body = (await resp.read()).decode("utf-8", "replace")[:200]
                        err = f"HTTP {status} {body}"
                    else:
                        chunks = []
                        ttft_recorded = False
                        content_recorded = False
                        async for chunk in resp.content.iter_chunked(4096):
                            chunks.append(chunk)
                            now = time.perf_counter()
                            txt = b"".join(chunks).decode("utf-8", "replace")
                            if not ttft_recorded and "event:started" in txt:
                                ttft_recorded = True
                                async with lock:
                                    ttfts.append((now - t0) * 1000)
                            if not content_recorded and "event:content" in txt:
                                content_recorded = True
                                async with lock:
                                    first_contents.append((now - t0) * 1000)
                        events, payloads = parse_sse(b"".join(chunks).decode("utf-8", "replace"))
                        if "error" in events:
                            codes = [p["data"].get("code") for p in payloads if p["event"] == "error"]
                            err = f"SSE error {codes}"
                        elif "done" not in events:
                            err = "SSE missing done"
                        elif "refusal" in events:
                            details["refusal"] += 1
                        else:
                            details["answered"] += 1
                        details[f"events:{len(events)}"] += 1
                details[f"chat:{status}"] += 1
                status_codes[status] += 1
        except Exception as exc:
            err = f"{type(exc).__name__}: {str(exc)[:120]}"
        latency = (time.perf_counter() - t0) * 1000
        async with lock:
            latencies.append(latency)
            endpoint_latency.setdefault(ep_name, []).append(latency)
            if err:
                errors.append(err)

    async def worker(idx: int):
        async with aiohttp.ClientSession(
            connector=aiohttp.TCPConnector(limit=args.concurrency * 2, keepalive_timeout=30),
        ) as s:
            while True:
                async with lock:
                    if args.requests > 0 and dispatched["n"] >= args.requests:
                        return
                    if args.duration > 0 and (time.perf_counter() - start) >= args.duration:
                        return
                    dispatched["n"] += 1
                await one_request(s, idx)

    workers = [asyncio.create_task(worker(i)) for i in range(args.concurrency)]
    await asyncio.gather(*workers)
    elapsed = time.perf_counter() - start
    await monitor.stop()

    total = len(latencies)
    return {
        "scenario": args.scenario,
        "concurrency": args.concurrency,
        "requested": args.requests,
        "duration_target_s": args.duration,
        "elapsed_s": round(elapsed, 2),
        "total_requests": total,
        "completed_requests": total - len(errors),
        "throughput_rps": round(total / elapsed, 2) if elapsed else 0,
        "error_count": len(errors),
        "error_rate_pct": round(len(errors) / total * 100, 2) if total else 0,
        "error_samples": dict(Counter(errors).most_common(8)),
        "latency": stats(latencies),
        "ttft": stats(ttfts),
        "first_content": stats(first_contents),
        "by_endpoint": {k: stats(v) for k, v in endpoint_latency.items()},
        "details": dict(details),
        "resources": monitor.summary(),
    }


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--scenario", required=True,
                    choices=["rest_mix", "session_window", "session_offset", "chat_refusal", "chat_retrieval", "chat_llm"])
    ap.add_argument("--concurrency", type=int, default=10)
    ap.add_argument("--requests", type=int, default=100)
    ap.add_argument("--duration", type=float, default=0)
    ap.add_argument("--timeout", type=float, default=180)
    ap.add_argument("--out", required=True)
    args = ap.parse_args()
    if args.duration > 0:
        args.requests = 0
    random.seed(42)
    result = asyncio.run(run_test(args))
    with open(args.out, "w", encoding="utf-8") as f:
        json.dump(result, f, ensure_ascii=False, indent=2)
    print(json.dumps({
        "scenario": result["scenario"],
        "concurrency": result["concurrency"],
        "total": result["total_requests"],
        "elapsed_s": result["elapsed_s"],
        "rps": result["throughput_rps"],
        "avg_ms": result["latency"]["avg_ms"],
        "p95_ms": result["latency"]["p95_ms"],
        "error_rate_pct": result["error_rate_pct"],
        "errors": result["error_samples"],
        "cpu": {k: v["cpu_core_pct_avg"] for k, v in result["resources"]["processes"].items()},
        "rss": {k: v["rss_mb_avg"] for k, v in result["resources"]["processes"].items()},
    }, ensure_ascii=False))


if __name__ == "__main__":
    main()
