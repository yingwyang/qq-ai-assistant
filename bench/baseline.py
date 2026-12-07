#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""可重复性能基线：一条命令跑「真实 UI 会话」。

会话形状取自前端实际请求顺序（frontend/src/services/api.js）：
  1. GET /api/messages/recent-groups                侧边栏（进首页就发）
  2. GET /api/messages/group/{g}/paged?page=0&size= 打开群，首屏
  3. GET /api/messages/group/{g}/before?...&size=    上滑翻页（keyset），重复 --pages 次

只读接口，不写库、不改业务代码。计时为「客户端视角全程」：建连(复用)+请求+读完响应体。
3 次取中位数；内存取后端进程工作集采样峰值。

python bench/baseline.py            # 默认 3 轮 × 20 会话
python bench/baseline.py --runs 5 --sessions 30 --pages 8
"""

import argparse
import base64
import hashlib
import hmac
import json
import os
import platform
import statistics
import subprocess
import sys
import threading
import time
from pathlib import Path

for _s in (sys.stdout, sys.stderr):     # Windows 控制台默认 GBK，统一 UTF-8
    if hasattr(_s, "reconfigure"):
        _s.reconfigure(encoding="utf-8", errors="replace")

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent                      # qq-ai-assistant/
ENV_FILE = ROOT / "backend" / ".env"


# ---------------------------------------------------------------- 配置

def read_env(path: Path) -> dict:
    out = {}
    if not path.exists():
        return out
    for line in path.read_text(encoding="utf-8", errors="replace").splitlines():
        line = line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        k, v = line.split("=", 1)
        out[k.strip()] = v.strip().strip('"').strip("'")
    return out


def mint_token(env: dict, uid: int, username: str, role: str, tv: int) -> str:
    """与 backend/target/mint-jwt.py 同一 claim 形状（sub/uid/tv/role/iat/exp）。"""
    secret = env.get("JWT_SECRET")
    if not secret:
        sys.exit("缺少 JWT_SECRET（读不到 backend/.env）")

    def b64(raw: bytes) -> str:
        return base64.urlsafe_b64encode(raw).rstrip(b"=").decode()

    now = int(time.time())
    header = {"alg": "HS256", "typ": "JWT"}
    payload = {"sub": username, "uid": uid, "tv": tv, "role": role, "iat": now, "exp": now + 3600}
    signing_input = b64(json.dumps(header, separators=(",", ":")).encode()) + "." + b64(
        json.dumps(payload, separators=(",", ":")).encode()
    )
    sig = hmac.new(secret.encode(), signing_input.encode(), hashlib.sha256).digest()
    return signing_input + "." + b64(sig)


# ---------------------------------------------------------------- 进程内存

class Sampler:
    """后端进程工作集采样器（Windows GetProcessMemoryInfo / Linux VmHWM）。"""

    def __init__(self, pid: int, interval_ms: int = 100):
        self.pid = pid
        self.interval = interval_ms / 1000.0
        self.samples = []
        self._stop = threading.Event()
        self._thread = None
        self.lifetime_peak = None
        self._impl = None
        if platform.system() == "Windows":
            self._impl = self._win_setup()
        elif Path(f"/proc/{pid}/status").exists():
            self._impl = "proc"

    # -- Windows
    def _win_setup(self):
        import ctypes
        from ctypes import wintypes

        class PROCESS_MEMORY_COUNTERS_EX(ctypes.Structure):
            _fields_ = [
                ("cb", wintypes.DWORD),
                ("PageFaultCount", wintypes.DWORD),
                ("PeakWorkingSetSize", ctypes.c_size_t),
                ("WorkingSetSize", ctypes.c_size_t),
                ("QuotaPeakPagedPoolUsage", ctypes.c_size_t),
                ("QuotaPagedPoolUsage", ctypes.c_size_t),
                ("QuotaPeakNonPagedPoolUsage", ctypes.c_size_t),
                ("QuotaNonPagedPoolUsage", ctypes.c_size_t),
                ("PagefileUsage", ctypes.c_size_t),
                ("PeakPagefileUsage", ctypes.c_size_t),
                ("PrivateUsage", ctypes.c_size_t),
            ]

        kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)
        psapi = ctypes.WinDLL("psapi", use_last_error=True)
        PROCESS_QUERY_INFORMATION = 0x0400
        PROCESS_VM_READ = 0x0010
        handle = kernel32.OpenProcess(PROCESS_QUERY_INFORMATION | PROCESS_VM_READ, False, self.pid)
        if not handle:
            raise OSError(f"OpenProcess 失败 pid={self.pid}")

        def read():
            c = PROCESS_MEMORY_COUNTERS_EX()
            c.cb = ctypes.sizeof(c)
            ok = psapi.GetProcessMemoryInfo(handle, ctypes.byref(c), c.cb)
            if not ok:
                raise OSError("GetProcessMemoryInfo 失败")
            self.lifetime_peak = c.PeakWorkingSetSize
            return c.WorkingSetSize

        return read

    def _read(self) -> int:
        if callable(self._impl):
            return self._impl()
        status = Path(f"/proc/{self.pid}/status").read_text()
        rss = hwm = None
        for line in status.splitlines():
            if line.startswith("VmRSS:"):
                rss = int(line.split()[1]) * 1024
            elif line.startswith("VmHWM:"):
                hwm = int(line.split()[1]) * 1024
        self.lifetime_peak = hwm
        return rss

    def _loop(self):
        while not self._stop.is_set():
            try:
                self.samples.append(self._read())
            except Exception:
                pass
            self._stop.wait(self.interval)

    def start(self):
        if self._impl is None:
            return
        self._thread = threading.Thread(target=self._loop, daemon=True)
        self._thread.start()

    def stop(self):
        if self._thread is None:
            return None
        self._stop.set()
        self._thread.join(timeout=2)
        return max(self.samples) if self.samples else None


def find_backend_pid() -> int:
    if platform.system() == "Windows":
        ps = subprocess.run(
            ["powershell", "-NoProfile", "-Command",
             "(Get-CimInstance Win32_Process -Filter \"Name='java.exe'\" | "
             "Where-Object { $_.CommandLine -like '*qq-ai-assistant*' } | "
             "Sort-Object CreationDate | Select-Object -Last 1).ProcessId"],
            capture_output=True, text=True)
        out = ps.stdout.strip()
        return int(out) if out.isdigit() else 0
    ps = subprocess.run(["pgrep", "-f", "qq-ai-assistant.*jar"], capture_output=True, text=True)
    pids = [p for p in ps.stdout.split() if p.isdigit()]
    return int(pids[-1]) if pids else 0


# ---------------------------------------------------------------- MySQL 计数

class DbCounters:
    KEYS = ["Questions", "Com_select", "Innodb_rows_read", "Handler_read_next",
            "Innodb_buffer_pool_read_requests"]

    def __init__(self, env: dict):
        self.ok = bool(env.get("DB_USERNAME") and env.get("DB_PASSWORD"))
        self.host = env.get("DB_HOST", "127.0.0.1")
        self.port = env.get("DB_PORT", "3306")
        self.user = env.get("DB_USERNAME")
        self.password = env.get("DB_PASSWORD")

    def _run(self, sql: str) -> str:
        p = subprocess.run(
            ["mysql", "-h", self.host, "-P", str(self.port), "-u", self.user,
             f"-p{self.password}", "--batch", "-N", "-e", sql],
            capture_output=True, text=True)
        if p.returncode != 0:
            raise RuntimeError(p.stderr.strip().splitlines()[-1] if p.stderr else "mysql 失败")
        return p.stdout

    def snapshot(self):
        if not self.ok:
            return None
        names = ",".join(f"'{k}'" for k in self.KEYS)
        try:
            out = self._run(f"SHOW GLOBAL STATUS WHERE Variable_name IN ({names})")
        except Exception as e:
            print(f"[bench] 跳过 DB 计数：{e}", file=sys.stderr)
            self.ok = False
            return None
        vals = {}
        for line in out.splitlines():
            parts = line.split("\t")
            if len(parts) == 2:
                vals[parts[0]] = int(parts[1])
        return vals


def delta(after: dict, before: dict) -> dict:
    if not after or not before:
        return {}
    return {k: after[k] - before[k] for k in after if k in before}


# ---------------------------------------------------------------- HTTP

import http.client


class Client:
    def __init__(self, base_url: str, token: str):
        u = base_url.replace("http://", "").replace("https://", "").rstrip("/")
        host, _, port = u.partition(":")
        self.host = host
        self.port = int(port or 80)
        self.token = token
        self.conn = None

    def _ensure(self):
        if self.conn is None:
            self.conn = http.client.HTTPConnection(self.host, self.port, timeout=30)

    def get(self, path: str):
        """返回 (耗时秒, 状态码, 字节数, 解析后的 data)。计时含读完响应体。"""
        self._ensure()
        headers = {"Authorization": f"Bearer {self.token}", "Accept": "application/json"}
        t0 = time.perf_counter()
        try:
            self.conn.request("GET", path, headers=headers)
            resp = self.conn.getresponse()
            body = resp.read()
        except (http.client.HTTPException, OSError):
            self.close()
            self._ensure()
            self.conn.request("GET", path, headers=headers)
            resp = self.conn.getresponse()
            body = resp.read()
        dt = time.perf_counter() - t0
        try:
            payload = json.loads(body)
        except Exception:
            payload = {}
        return dt, resp.status, len(body), payload

    def close(self):
        if self.conn is not None:
            try:
                self.conn.close()
            finally:
                self.conn = None


# ---------------------------------------------------------------- 会话

def one_session(cli: Client, group: str, size: int, pages: int, stats: list):
    """一次真实会话；stats 收集 (kind, 秒, 字节, 状态码, 消息数)。"""
    dt, code, n, payload = cli.get("/api/messages/recent-groups")
    stats.append(("recent-groups", dt, n, code, 0))
    if code != 200:
        raise SystemExit(f"recent-groups 返回 {code}: {payload}")

    dt, code, n, payload = cli.get(f"/api/messages/group/{group}/paged?page=0&size={size}")
    msgs = (payload.get("data") or {}).get("messages") or []
    stats.append(("paged p0", dt, n, code, len(msgs)))
    if code != 200 or not msgs:
        raise SystemExit(f"paged 返回 {code}，消息 {len(msgs)} 条")
    cur = msgs[-1]

    for i in range(pages):
        path = (f"/api/messages/group/{group}/before"
                f"?beforeRecvMs={cur['serverRecvMs']}&beforeId={cur['id']}&size={size}")
        dt, code, n, payload = cli.get(path)
        page = (payload.get("data") or {}).get("messages") or []
        stats.append((f"before p{i + 1}", dt, n, code, len(page)))
        if code != 200:
            raise SystemExit(f"before 返回 {code}: {payload}")
        if not page:
            break
        cur = page[-1]


def pct(vals, q):
    if not vals:
        return 0.0
    vals = sorted(vals)
    idx = min(len(vals) - 1, int(round((len(vals) - 1) * q)))
    return vals[idx]


# ---------------------------------------------------------------- 主流程

def main():
    ap = argparse.ArgumentParser(description="qq-ai-assistant 可重复性能基线")
    ap.add_argument("--base-url", default="http://127.0.0.1:8081")
    ap.add_argument("--group", default="1121567934")
    ap.add_argument("--uid", type=int, default=2)
    ap.add_argument("--username", default="xx")
    ap.add_argument("--role", default="ADMIN")
    ap.add_argument("--tv", type=int, default=6)
    ap.add_argument("--runs", type=int, default=3)
    ap.add_argument("--sessions", type=int, default=20)
    ap.add_argument("--pages", type=int, default=4)
    ap.add_argument("--size", type=int, default=50)
    ap.add_argument("--json-out", default="")
    args = ap.parse_args()

    env = read_env(ENV_FILE)
    token = mint_token(env, args.uid, args.username, args.role, args.tv)
    cli = Client(args.base_url, token)

    pid = find_backend_pid()
    sampler_probe = Sampler(pid) if pid else None
    db = DbCounters(env)

    reqs_per_session = 2 + args.pages
    print(f"[bench] {args.base_url} group={args.group} uid={args.uid} "
          f"会话={args.sessions}×({reqs_per_session} 请求) 轮数={args.runs}")
    print(f"[bench] 后端 pid={pid or '未找到'} | DB 计数={'on' if db.ok else 'off'}")

    # 预热（不计入）：连接、JVM/Tomcat、MySQL 缓存
    warm = []
    one_session(cli, args.group, args.size, args.pages, warm)

    runs = []
    for r in range(1, args.runs + 1):
        before_db = db.snapshot()
        sampler = Sampler(pid) if pid else None
        if sampler:
            sampler.start()
        stats = []
        t0 = time.perf_counter()
        for _ in range(args.sessions):
            one_session(cli, args.group, args.size, args.pages, stats)
        wall = time.perf_counter() - t0
        peak = sampler.stop() if sampler else None
        after_db = db.snapshot()

        total_msgs = sum(s[4] for s in stats)
        ok = sum(1 for s in stats if s[3] == 200)
        bad = len(stats) - ok
        d = delta(after_db, before_db)
        runs.append({"run": r, "wall_s": wall, "requests": len(stats), "http_200": ok,
                     "http_bad": bad, "messages": total_msgs, "peak_rss": peak,
                     "db": d, "stats": stats})
        print(f"[bench] run {r}: {wall:.3f}s | 请求 {len(stats)} (200:{ok} 其他:{bad}) | "
              f"消息 {total_msgs} | 峰值RSS {peak / 1048576:.1f}MB" if peak
              else f"[bench] run {r}: {wall:.3f}s | 消息 {total_msgs}")
        if d:
            print("        DBΔ " + " ".join(f"{k}={v}" for k, v in d.items()))

    walls = sorted(r["wall_s"] for r in runs)
    median_wall = statistics.median(walls)
    peaks = [r["peak_rss"] for r in runs if r["peak_rss"]]
    all_stats = [s for r in runs for s in r["stats"]]

    print("\n=== 基线 ===")
    print(f"总耗时   中位数 {median_wall:.3f}s   (min {walls[0]:.3f} / max {walls[-1]:.3f}, n={len(walls)})")
    if peaks:
        print(f"内存峰值 采样 {max(peaks) / 1048576:.1f}MB"
              + (f" | 进程生命周期峰 {sampler_probe.lifetime_peak / 1048576:.1f}MB"
                 if sampler_probe and sampler_probe.lifetime_peak else ""))
    print(f"计数     {len(all_stats)} 请求 / {sum(s[4] for s in all_stats)} 消息 / "
          f"200:{sum(1 for s in all_stats if s[3] == 200)} "
          f"其他:{sum(1 for s in all_stats if s[3] != 200)}")
    print("分端点   " + " | ".join(
        f"{k} p50={pct([s[1] for s in all_stats if s[0].split()[0] == k], .5) * 1000:.1f}ms"
        f" p95={pct([s[1] for s in all_stats if s[0].split()[0] == k], .95) * 1000:.1f}ms"
        for k in ("recent-groups", "paged", "before")))
    if runs[0]["db"]:
        print("DB 增量   " + " ".join(f"{k}={v}" for k, v in runs[0]["db"].items())
              + f"（{args.sessions} 会话）")

    out = {
        "ts": time.strftime("%Y-%m-%dT%H:%M:%S%z"),
        "base_url": args.base_url, "group": args.group, "uid": args.uid,
        "sessions": args.sessions, "pages": args.pages, "size": args.size,
        "runs": len(runs),
        "wall_median_s": round(median_wall, 4),
        "wall_min_s": round(walls[0], 4), "wall_max_s": round(walls[-1], 4),
        "peak_rss_mb": round(max(peaks) / 1048576, 1) if peaks else None,
        "requests": len(all_stats), "messages": sum(s[4] for s in all_stats),
        "http_bad": sum(1 for s in all_stats if s[3] != 200),
        "db_delta": runs[0]["db"],
    }
    print("BASELINE_JSON " + json.dumps(out, ensure_ascii=False))
    if args.json_out:
        p = Path(args.json_out)
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")
        print(f"[bench] 已写入 {p}")


if __name__ == "__main__":
    main()
