#!/usr/bin/env python3
"""Safe, resumable RAG backlog backfill using only the Python standard library.

The backend endpoint remains the source of truth:

1. Read the per-group pending count.
2. Queue one bounded batch with POST /api/kb/reindex.
3. Wait until pending actually drops and remains stable.
4. Persist a checkpoint and a JSON report before starting the next batch.

The token is read from QQAI_TOKEN by default. It is never written to a
checkpoint, report, command output, or command-line argument by this tool.
"""

from __future__ import annotations

import argparse
import json
import os
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from datetime import datetime, timezone
from pathlib import Path


DEFAULT_BASE = "http://127.0.0.1:8081"
MAX_LIMIT = 5000
RETRYABLE_HTTP = {429, 500, 502, 503, 504}
REPO_ROOT = Path(__file__).resolve().parents[2]
DEFAULT_RUN_DIR = REPO_ROOT / "bench" / "rag" / "runs"


class BackfillError(RuntimeError):
    """Raised for a controlled backfill failure."""


class NoProgressError(BackfillError):
    """Raised when a queued batch does not reduce pending within the grace period."""


def utc_now() -> str:
    return datetime.now(timezone.utc).isoformat()


def atomic_write_json(path: Path, value) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    temp = path.with_name(path.name + ".tmp")
    with temp.open("w", encoding="utf-8", newline="\n") as handle:
        json.dump(value, handle, ensure_ascii=False, indent=2, sort_keys=True)
        handle.write("\n")
        handle.flush()
        os.fsync(handle.fileno())
    os.replace(temp, path)


def load_groups(groups_csv: str = "", groups_file: str = "") -> list[str]:
    groups: list[str] = []
    if groups_csv:
        groups.extend(item.strip() for item in groups_csv.split(",") if item.strip())
    if groups_file:
        with open(groups_file, "r", encoding="utf-8") as handle:
            for line in handle:
                value = line.strip()
                if not value or value.startswith("#"):
                    continue
                groups.append(value.split()[0])

    seen: set[str] = set()
    result: list[str] = []
    for group_id in groups:
        if group_id not in seen:
            seen.add(group_id)
            result.append(group_id)
    return result


def resolve_token(token: str = "", token_file: str = "", env_name: str = "QQAI_TOKEN") -> str:
    value = token.strip() if token else ""
    if not value and env_name:
        value = os.environ.get(env_name, "").strip()
    if not value and token_file:
        with open(token_file, "r", encoding="utf-8") as handle:
            value = handle.read().strip()
    if not value:
        raise BackfillError(
            f"缺少管理员 JWT：设置环境变量 {env_name}，或使用 --token-file"
        )
    return value


def request_json(
    method: str,
    url: str,
    token: str,
    timeout: float = 120,
    retries: int = 3,
    retry_backoff: float = 1.5,
) -> dict:
    """Call a same-origin API with bounded retries for transient failures."""
    last_error: Exception | None = None
    for attempt in range(max(1, retries)):
        request = urllib.request.Request(url, method=method)
        request.add_header("Cookie", "qqai_token=" + token)
        request.add_header("Accept", "application/json")
        try:
            with urllib.request.urlopen(request, timeout=timeout) as response:
                raw = response.read().decode("utf-8")
            payload = json.loads(raw)
            if payload.get("code") not in (200, None):
                raise BackfillError("接口返回错误: " + str(payload)[:300])
            return payload.get("data", {})
        except urllib.error.HTTPError as exc:
            last_error = exc
            if exc.code not in RETRYABLE_HTTP or attempt + 1 >= retries:
                raise BackfillError(f"HTTP {exc.code}: {url}") from exc
        except (urllib.error.URLError, TimeoutError, json.JSONDecodeError) as exc:
            last_error = exc
            if attempt + 1 >= retries:
                raise BackfillError(f"请求失败: {url}: {exc}") from exc
        time.sleep(max(0.0, retry_backoff) * (2 ** attempt))
    raise BackfillError(f"请求失败: {url}: {last_error}")


def get_group_status(base: str, token: str, group_id: str, **request_options) -> dict:
    query = urllib.parse.urlencode({"groupId": group_id})
    return request_json("GET", f"{base}/api/kb/status?{query}", token, **request_options)


def reindex_group(base: str, token: str, group_id: str, limit: int, **request_options) -> int:
    query = urllib.parse.urlencode({"groupId": group_id, "limit": limit})
    data = request_json("POST", f"{base}/api/kb/reindex?{query}", token, **request_options)
    return int(data.get("queued", 0))


def wait_for_progress(
    base: str,
    token: str,
    group_id: str,
    baseline_pending: int,
    interval: float,
    stable_seconds: float,
    wait_timeout: float,
    no_progress_timeout: float = 90.0,
    status_reader=get_group_status,
) -> dict:
    """Wait until pending drops below baseline and then stays stable."""
    deadline = time.time() + max(1.0, wait_timeout)
    no_progress_deadline = time.time() + max(1.0, no_progress_timeout)
    last_pending = baseline_pending
    stable_for = 0.0
    while time.time() < deadline:
        time.sleep(max(0.1, interval))
        data = status_reader(base, token, group_id)
        pending = int(data.get("pending", 0))
        if pending < baseline_pending:
            if pending == last_pending:
                stable_for += max(0.1, interval)
            else:
                last_pending = pending
                stable_for = 0.0
            if stable_for >= max(0.0, stable_seconds):
                return data
        else:
            stable_for = 0.0
            if time.time() >= no_progress_deadline:
                raise NoProgressError(
                    f"排队后 {no_progress_timeout:.0f}s 内 pending 未下降，baseline={baseline_pending}"
                )
    raise BackfillError(
        f"等待 {wait_timeout:.0f}s 后 pending 未下降到 {baseline_pending} 以下"
    )


def checkpoint_template(base: str) -> dict:
    return {
        "version": 1,
        "base": base,
        "createdAt": utc_now(),
        "updatedAt": utc_now(),
        "groups": {},
    }


def load_checkpoint(path: Path, base: str, fresh: bool = False) -> dict:
    if fresh or not path.exists():
        return checkpoint_template(base)
    try:
        value = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError):
        return checkpoint_template(base)
    if value.get("version") != 1 or value.get("base") != base:
        return checkpoint_template(base)
    value.setdefault("groups", {})
    return value


def run_backfill(args: argparse.Namespace) -> tuple[dict, int]:
    base = args.base.rstrip("/")
    token = resolve_token(args.token, args.token_file, args.token_env)
    groups = load_groups(args.groups, args.groups_file)
    if not groups:
        raise BackfillError("缺少群列表：--groups 或 --groups-file")

    batch_size = max(1, min(args.batch, MAX_LIMIT))
    checkpoint_path = Path(args.checkpoint_file)
    report_path = Path(args.report_file)
    checkpoint = load_checkpoint(checkpoint_path, base, args.fresh)
    started_at = utc_now()
    deadline = time.time() + args.max_runtime_minutes * 60 if args.max_runtime_minutes > 0 else None

    initial_pending_total = 0
    final_pending_total = 0
    queued_total = 0
    indexed_gain_total = 0
    errors: list[str] = []
    group_reports: list[dict] = []
    stopped_early = False

    print(
        f"[start] groups={len(groups)} batch={batch_size} dry_run={args.dry_run} base={base}",
        flush=True,
    )

    for index, group_id in enumerate(groups, 1):
        if deadline is not None and time.time() >= deadline:
            stopped_early = True
            print("[stop] 达到 max-runtime-minutes，保存断点后退出", flush=True)
            break

        group_started = utc_now()
        queued_group = 0
        indexed_gain_group = 0
        try:
            data = get_group_status(
                base, token, group_id,
                retries=args.http_retries, retry_backoff=args.retry_backoff,
            )
            initial_pending = int(data.get("pending", 0))
            initial_indexed = int(data.get("indexed", 0))
            initial_pending_total += initial_pending
            pending = initial_pending
            indexed = initial_indexed
            batches = 0

            if args.dry_run:
                print(
                    f"[dry-run] {index}/{len(groups)} {group_id} "
                    f"pending={pending} indexed={indexed}",
                    flush=True,
                )
            else:
                checkpoint["groups"][group_id] = {
                    "status": "running",
                    "initialPending": initial_pending,
                    "pending": pending,
                    "indexed": indexed,
                    "queued": 0,
                    "indexedGain": 0,
                    "batches": 0,
                    "startedAt": group_started,
                    "updatedAt": utc_now(),
                }
                atomic_write_json(checkpoint_path, {**checkpoint, "updatedAt": utc_now()})

                while pending > 0 and batches < args.max_batches:
                    if deadline is not None and time.time() >= deadline:
                        stopped_early = True
                        break
                    limit = min(batch_size, pending)
                    queued = reindex_group(
                        base, token, group_id, limit,
                        retries=args.http_retries, retry_backoff=args.retry_backoff,
                    )
                    if queued <= 0:
                        raise BackfillError(f"queued=0 但 pending={pending}")
                    queued_group += queued
                    checkpoint["groups"][group_id]["queued"] = queued_group
                    checkpoint["groups"][group_id]["updatedAt"] = utc_now()
                    atomic_write_json(checkpoint_path, {**checkpoint, "updatedAt": utc_now()})

                    try:
                        data = wait_for_progress(
                            base,
                            token,
                            group_id,
                            pending,
                            args.interval,
                            args.stable_seconds,
                            args.wait_timeout,
                            args.no_progress_timeout,
                        )
                    except NoProgressError as exc:
                        residual_pending = int(get_group_status(
                            base, token, group_id,
                            retries=args.http_retries, retry_backoff=args.retry_backoff,
                        ).get("pending", pending))
                        if residual_pending != pending:
                            raise BackfillError(
                                f"{exc}；复核 pending 已变为 {residual_pending}，请重跑断点"
                            ) from exc
                        checkpoint["groups"][group_id]["status"] = "residual"
                        checkpoint["groups"][group_id]["residualPending"] = pending
                        checkpoint["groups"][group_id]["residualReason"] = str(exc)
                        checkpoint["groups"][group_id]["updatedAt"] = utc_now()
                        atomic_write_json(checkpoint_path, {**checkpoint, "updatedAt": utc_now()})
                        print(
                            f"  [residual] {group_id} pending={pending} 在 "
                            f"{args.no_progress_timeout}s 内未下降；按旧 pending 口径的不可索引残留处理",
                            flush=True,
                        )
                        break
                    new_pending = int(data.get("pending", 0))
                    new_indexed = int(data.get("indexed", 0))
                    if new_pending >= pending:
                        raise BackfillError(f"排队 {queued} 条后 pending 未下降: {pending}->{new_pending}")

                    progress = max(0, new_indexed - indexed)
                    pending = new_pending
                    indexed = new_indexed
                    batches += 1
                    indexed_gain_group += progress
                    checkpoint["groups"][group_id].update({
                        "status": "running",
                        "pending": pending,
                        "indexed": indexed,
                        "queued": queued_group,
                        "indexedGain": indexed_gain_group,
                        "batches": batches,
                        "updatedAt": utc_now(),
                    })
                    atomic_write_json(checkpoint_path, {**checkpoint, "updatedAt": utc_now()})
                    print(
                        f"  batch {batches}: queued={queued} indexed+={progress} "
                        f"pending={pending}",
                        flush=True,
                    )

                if (pending > 0 and not stopped_early
                        and checkpoint["groups"][group_id].get("status") != "residual"):
                    raise BackfillError(f"达到最大批次数 {args.max_batches}，仍 pending={pending}")
                if checkpoint["groups"][group_id].get("status") != "residual":
                    checkpoint["groups"][group_id]["status"] = "stopped" if stopped_early else "completed"
                checkpoint["groups"][group_id]["finishedAt"] = utc_now()
                atomic_write_json(checkpoint_path, {**checkpoint, "updatedAt": utc_now()})
                print(
                    f"[{index}/{len(groups)}] {group_id} "
                    f"pending {initial_pending}->{pending}",
                    flush=True,
                )

            queued_total += queued_group
            indexed_gain_total += indexed_gain_group
            final_pending_total += pending
            group_reports.append({
                "groupId": group_id,
                "status": (
                    "residual" if checkpoint["groups"].get(group_id, {}).get("status") == "residual"
                    else "stopped" if stopped_early
                    else "dry-run" if args.dry_run
                    else "completed"
                ),
                "initialPending": initial_pending,
                "pending": pending,
                "initialIndexed": initial_indexed,
                "indexed": indexed,
                "queued": queued_group,
                "indexedGain": indexed_gain_group,
                "batches": batches,
            })
        except Exception as exc:  # Continue other groups, report all failures.
            message = f"{group_id}: {exc}"
            errors.append(message)
            if not args.dry_run and group_id in checkpoint["groups"]:
                checkpoint["groups"][group_id]["status"] = "error"
                checkpoint["groups"][group_id]["error"] = str(exc)
                checkpoint["groups"][group_id]["updatedAt"] = utc_now()
                atomic_write_json(checkpoint_path, {**checkpoint, "updatedAt": utc_now()})
            group_reports.append({
                "groupId": group_id,
                "status": "error",
                "error": str(exc),
            })
            print(f"  [error] {message}", flush=True)

        if stopped_early:
            break

    report = {
        "version": 1,
        "startedAt": started_at,
        "finishedAt": utc_now(),
        "base": base,
        "dryRun": bool(args.dry_run),
        "batch": batch_size,
        "groupsRequested": len(groups),
        "groupsProcessed": len(group_reports),
        "initialPendingTotal": initial_pending_total,
        "finalPendingTotal": final_pending_total,
        "queuedTotal": queued_total,
        "indexedGainTotal": indexed_gain_total,
        "stoppedEarly": stopped_early,
        "errors": errors,
        "groups": group_reports,
    }
    atomic_write_json(report_path, report)
    print(
        f"[done] pending {initial_pending_total}->{final_pending_total} "
        f"queued={queued_total} indexed+={indexed_gain_total} errors={len(errors)}",
        flush=True,
    )
    for message in errors:
        print("  ERROR " + message, flush=True)

    exit_code = 1 if errors else (3 if stopped_early else 0)
    return report, exit_code


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description="按群分批回填 RAG 知识库")
    parser.add_argument("--base", default=DEFAULT_BASE)
    parser.add_argument("--token", default="", help="管理员 JWT；建议改用 QQAI_TOKEN 环境变量")
    parser.add_argument("--token-file", default="")
    parser.add_argument("--token-env", default="QQAI_TOKEN")
    parser.add_argument("--groups", default="", help="逗号分隔群号（或 --groups-file）")
    parser.add_argument("--groups-file", default="")
    parser.add_argument("--batch", type=int, default=1000)
    parser.add_argument("--interval", type=float, default=2.0)
    parser.add_argument("--stable-seconds", type=float, default=20.0)
    parser.add_argument("--wait-timeout", type=float, default=1800.0)
    parser.add_argument("--no-progress-timeout", type=float, default=90.0)
    parser.add_argument("--max-batches", type=int, default=500)
    parser.add_argument("--max-runtime-minutes", type=float, default=0)
    parser.add_argument("--http-retries", type=int, default=3)
    parser.add_argument("--retry-backoff", type=float, default=1.5)
    parser.add_argument("--dry-run", action="store_true")
    parser.add_argument("--fresh", action="store_true", help="忽略旧断点")
    parser.add_argument("--checkpoint-file", default=str(DEFAULT_RUN_DIR / "kb-backfill-checkpoint.json"))
    parser.add_argument("--report-file", default=str(DEFAULT_RUN_DIR / "kb-backfill-latest.json"))
    return parser


def main(argv: list[str] | None = None) -> int:
    for stream in (sys.stdout, sys.stderr):
        try:
            stream.reconfigure(encoding="utf-8", errors="replace")
        except (AttributeError, OSError):
            pass
    args = build_parser().parse_args(argv)
    try:
        _, exit_code = run_backfill(args)
        return exit_code
    except KeyboardInterrupt:
        print("[stop] 收到中断信号；已完成的批和断点已落盘", file=sys.stderr, flush=True)
        return 130
    except BackfillError as exc:
        print(f"[fatal] {exc}", file=sys.stderr, flush=True)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
