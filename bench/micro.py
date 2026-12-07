#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""单端点微基准：把「延迟」和「CPU」分开量。

对每个端点跑 N 次，量三样东西：
  - 客户端延迟（发出→读完响应体）
  - 后端进程 CPU 增量（TotalProcessorTime）
  - mysqld 进程 CPU 增量

用途：区分「等别人」（CPU/请求远小于延迟）和「自己算」（CPU 接近延迟）。

python bench/micro.py --n 100
"""

import argparse
import os
import statistics
import subprocess
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import baseline as B  # noqa: E402


def proc_seconds(pid: int) -> float:
    if not pid:
        return 0.0
    ps = subprocess.run(
        ["powershell", "-NoProfile", "-Command",
         f"(Get-Process -Id {pid}).TotalProcessorTime.TotalSeconds"],
        capture_output=True, text=True)
    out = ps.stdout.strip()
    return float(out) if out else 0.0


def mysql_pid() -> int:
    ps = subprocess.run(
        ["powershell", "-NoProfile", "-Command", "(Get-Process mysqld -ErrorAction SilentlyContinue).Id"],
        capture_output=True, text=True)
    out = ps.stdout.strip().splitlines()
    return int(out[0]) if out and out[0].strip().isdigit() else 0


def pct(vals, q):
    vals = sorted(vals)
    return vals[min(len(vals) - 1, int(round((len(vals) - 1) * q)))]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--base-url", default="http://127.0.0.1:8081")
    ap.add_argument("--group", default="1121567934")
    ap.add_argument("--uid", type=int, default=2)
    ap.add_argument("--username", default="xx")
    ap.add_argument("--role", default="ADMIN")
    ap.add_argument("--tv", type=int, default=6)
    ap.add_argument("--n", type=int, default=100)
    ap.add_argument("--size", type=int, default=50)
    args = ap.parse_args()

    env = B.read_env(B.ENV_FILE)
    cli = B.Client(args.base_url, B.mint_token(env, args.uid, args.username, args.role, args.tv))
    jpid = B.find_backend_pid()
    mpid = mysql_pid()

    # 取一个页内游标
    _, _, _, payload = cli.get(f"/api/messages/group/{args.group}/paged?page=0&size={args.size}")
    msgs = (payload.get("data") or {}).get("messages") or []
    cur = msgs[-1]
    paths = {
        "recent-groups": "/api/messages/recent-groups",
        "paged": f"/api/messages/group/{args.group}/paged?page=0&size={args.size}",
        "before": (f"/api/messages/group/{args.group}/before"
                   f"?beforeRecvMs={cur['serverRecvMs']}&beforeId={cur['id']}&size={args.size}"),
    }

    print(f"[micro] java pid={jpid} mysqld pid={mpid} n={args.n}")
    print(f"{'端点':<14}{'avg':>8}{'p50':>8}{'p95':>8}{'java CPU':>11}{'mysqld CPU':>12}{'字节':>9}")
    for name, path in paths.items():
        for _ in range(5):            # 预热
            cli.get(path)
        j0, m0 = proc_seconds(jpid), proc_seconds(mpid)
        t0 = time.perf_counter()
        lat, nbytes = [], 0
        for _ in range(args.n):
            dt, code, n, _ = cli.get(path)
            if code != 200:
                raise SystemExit(f"{name} 返回 {code}")
            lat.append(dt)
            nbytes += n
        wall = time.perf_counter() - t0
        j1, m1 = proc_seconds(jpid), proc_seconds(mpid)
        jcpu = (j1 - j0) / args.n * 1e6
        mcpu = (m1 - m0) / args.n * 1e6
        print(f"{name:<14}{statistics.mean(lat) * 1000:>7.2f} "
              f"{pct(lat, .5) * 1000:>7.2f} {pct(lat, .95) * 1000:>7.2f} "
              f"{jcpu:>9.0f}µs {mcpu:>10.0f}µs {nbytes // args.n:>8}")
        print(f"{'':14}CPU 合计 {(jcpu + mcpu) / 1000:.2f}ms / 延迟 {statistics.mean(lat) * 1000:.2f}ms "
              f"→ 等待占 {(1 - (jcpu + mcpu) / 1000 / (statistics.mean(lat) * 1000)) * 100:.0f}%")


if __name__ == "__main__":
    main()
