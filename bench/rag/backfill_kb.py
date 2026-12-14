#!/usr/bin/env python3
"""按群分批回填 RAG 知识库（仅用标准库）。

流程：查询群 pending → POST /api/kb/reindex 投递一批 → 等待 pending 实际下降
→ 再投下一批。等待是为了避免同一批未索引消息被重复入队（reindex 只取当前
未索引消息，但入队后到落库之间存在窗口）。

鉴权：管理员 JWT，通过 Cookie `qqai_token` 传递。

示例：
  python bench/rag/backfill_kb.py --token-file admin.jwt --batch 1000
  python bench/rag/backfill_kb.py --token-file admin.jwt --groups 1134557346,674405515
  python bench/rag/backfill_kb.py --token-file admin.jwt --dry-run
"""

import argparse
import json
import sys
import time
import urllib.parse
import urllib.request

DEFAULT_BASE = "http://127.0.0.1:8081"
MAX_LIMIT = 5000


def request_json(method, url, token, timeout=120):
    req = urllib.request.Request(url, method=method)
    req.add_header("Cookie", "qqai_token=" + token)
    req.add_header("Accept", "application/json")
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        raw = resp.read().decode("utf-8")
    data = json.loads(raw)
    if data.get("code") not in (200, None):
        raise RuntimeError("接口返回错误: " + str(data)[:300])
    return data.get("data", {})



def get_pending(base, token, group_id):
    url = f"{base}/api/kb/status?groupId={urllib.parse.quote(group_id)}"
    data = request_json("GET", url, token)
    return int(data.get("pending", 0)), data


def reindex(base, token, group_id, limit):
    url = (f"{base}/api/kb/reindex?groupId={urllib.parse.quote(group_id)}"
           f"&limit={limit}")
    data = request_json("POST", url, token)
    return int(data.get("queued", 0))


def load_groups(args):
    groups = []
    if args.groups:
        groups.extend(g.strip() for g in args.groups.split(",") if g.strip())
    if args.groups_file:
        with open(args.groups_file, "r", encoding="utf-8") as fh:
            for line in fh:
                gid = line.strip().split()[0] if line.strip() else ""
                if gid and not gid.startswith("#"):
                    groups.append(gid)
    # 去重保持顺序
    seen = set()
    result = []
    for g in groups:
        if g not in seen:
            seen.add(g)
            result.append(g)
    return result


def main():
    ap = argparse.ArgumentParser(description="按群分批回填 RAG 知识库")
    ap.add_argument("--base", default=DEFAULT_BASE)
    ap.add_argument("--token", default="")
    ap.add_argument("--token-file", default="")
    ap.add_argument("--groups", default="", help="逗号分隔群号（或 --groups-file）")
    ap.add_argument("--groups-file", default="")
    ap.add_argument("--batch", type=int, default=2000)
    ap.add_argument("--interval", type=float, default=2.0)
    ap.add_argument("--stable-seconds", type=float, default=15.0,
                    help="pending 连续不变多久视为本批已处理完")
    ap.add_argument("--wait-timeout", type=float, default=1800.0)
    ap.add_argument("--dry-run", action="store_true")
    ap.add_argument("--max-batches", type=int, default=500)
    args = ap.parse_args()

    token = args.token
    if not token and args.token_file:
        with open(args.token_file, "r", encoding="utf-8") as fh:
            token = fh.read().strip()
    if not token:
        sys.exit("缺少管理员 JWT：--token-file 或 --token")
    base = args.base.rstrip("/")
    groups = load_groups(args)
    if not groups:
        sys.exit("缺少群列表：--groups 或 --groups-file")

    batch_size = max(1, min(args.batch, MAX_LIMIT))
    print(f"[start] groups={len(groups)} batch={batch_size} base={base}", flush=True)

    total_done = 0
    errors = []
    for gi, group_id in enumerate(groups, 1):
        try:
            pending, data = get_pending(base, token, group_id)
            if args.dry_run:
                print(f"[dry-run] {gi}/{len(groups)} {group_id} pending={pending} "
                      f"indexed={data.get('indexed')}", flush=True)
                continue
            if pending <= 0:
                print(f"[{gi}/{len(groups)}] {group_id} pending=0 跳过", flush=True)
                continue
            print(f"[{gi}/{len(groups)}] {group_id} 开始，累计待索引={pending}", flush=True)
            batches = 0
            while pending > 0 and batches < args.max_batches:
                baseline_pending = pending
                indexed_before = int(data.get("indexed", 0))
                limit = min(batch_size, pending)
                queued = reindex(base, token, group_id, limit)
                if queued <= 0:
                    raise RuntimeError(f"queued=0 但 pending={pending}，已停止该群")
                # 先看到 pending 下降说明消费者在动；之后连续 stable-seconds 不变
                # 视为本批已处理完（包括全部被切片器跳过、pending 从未变化的情况）。
                last_pending = pending
                stable_for = 0.0
                deadline = time.time() + args.wait_timeout
                while time.time() < deadline:
                    time.sleep(args.interval)
                    new_pending, new_data = get_pending(base, token, group_id)
                    data = new_data
                    if new_pending != last_pending:
                        last_pending = new_pending
                        stable_for = 0.0
                    else:
                        stable_for += args.interval
                        if stable_for >= args.stable_seconds:
                            break
                else:
                    raise RuntimeError(
                        f"等待 {args.wait_timeout}s 后 pending 仍未稳定（queued={queued}）")
                pending = last_pending
                indexed_after = int(data.get("indexed", 0))
                progressed = indexed_after - indexed_before
                batches += 1
                total_done += progressed
                print(f"  batch {batches}: queued={queued} indexed +{progressed} "
                      f"pending={pending}", flush=True)
                if pending >= baseline_pending:
                    # 本批没有减少 pending：剩余是切片器跳过的纯 CQ/占位等消息，
                    # 即使 indexed 因实时新消息而增长也不再继续重投
                    print(f"  [notice] {group_id} 本批 pending 未下降（{baseline_pending}->{pending}），"
                          f"按不可索引/异常残留处理", flush=True)
                    break
                if progressed <= 0:
                    # 剩余可能是过短/占位等被切片器跳过的消息，或失败在 DLQ；留作人工核对
                    print(f"  [notice] {group_id} 本批无新增索引，剩余 pending={pending} "
                          f"按不可索引/异常残留处理", flush=True)
                    break
            if pending > 0 and batches >= args.max_batches:
                raise RuntimeError(f"达到最大批次数 {args.max_batches}，仍 pending={pending}")
        except Exception as e:  # 单群失败不阻塞后续群，最后统一报告
            msg = f"{group_id}: {e}"
            errors.append(msg)
            print("  [error] " + msg, flush=True)

    print(f"[done] 累计投递={total_done} 错误群={len(errors)}", flush=True)
    for m in errors:
        print("  ERROR " + m, flush=True)
    if errors:
        sys.exit(1)


if __name__ == "__main__":
    main()
