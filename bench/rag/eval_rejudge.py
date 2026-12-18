#!/usr/bin/env python3
"""对已保存的完整回答复评，不重新作答；用于同一回答上的裁判偏差对照。"""
import argparse
import concurrent.futures
import csv
import json
import os
import re
import sys
import threading
import time

import eval_answer

FIELDS = ["id", "type", "mode", "run", "score", "judge_status", "judge_model", "judge_latency_ms", "answer_sha256",
          "answer_status", "answer", "answer_chars"]


def run_rejudge_one(row, question, gold, judge_model, attempts):
    digest = eval_answer.sha256_text(row["answer"])
    if row.get("answer_sha256") and row["answer_sha256"] != digest:
        raise ValueError("answer_sha256 mismatch")
    started = time.perf_counter()
    try:
        score = eval_answer.call_with_retry(
            lambda: eval_answer.judge(question, gold, row["answer"], judge_model=judge_model), attempts=attempts)
        ok = 1 <= int(score) <= 5
        return {"id": row["id"], "type": row["type"], "mode": row["mode"], "run": int(row["run"]),
                "score": int(score) if ok else 0, "judge_status": "ok" if ok else "judge_error",
                "judge_model": judge_model, "judge_latency_ms": round((time.perf_counter() - started) * 1000),
                "answer_sha256": digest, "answer_status": "ok", "answer": row["answer"], "answer_chars": len(row["answer"])}
    except Exception:
        return {"id": row["id"], "type": row["type"], "mode": row["mode"], "run": int(row["run"]),
                "score": 0, "judge_status": "judge_error", "judge_model": judge_model,
                "judge_latency_ms": round((time.perf_counter() - started) * 1000), "answer_sha256": digest,
                "answer_status": "ok", "answer": row["answer"], "answer_chars": len(row["answer"])}


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--answers", required=True, help="eval_answer 输出的完整回答+独立评分的 CSV")
    ap.add_argument("--prepared", required=True, help="同一轮快照 contexts.jsonl（提供问题与 gold，不重新检索）")
    ap.add_argument("--judge-model", default=eval_answer.DEFAULT_MODEL)
    ap.add_argument("--modes", default="none,full,rag")
    ap.add_argument("--run-dir", required=True)
    ap.add_argument("--tag", default="legacy")
    ap.add_argument("--out", default="")
    ap.add_argument("--workers", type=int, default=4)
    ap.add_argument("--resume", action="store_true")
    ap.add_argument("--max-attempts", type=int, default=3)
    args = ap.parse_args()
    if not re.fullmatch(r"[A-Za-z0-9_.-]+", args.tag) or args.workers < 1:
        print("tag/workers 无效", file=sys.stderr)
        return 2
    prepared = {}
    with open(args.prepared, encoding="utf-8") as f:
        for line in f:
            if line.strip():
                item = json.loads(line)
                prepared[str(item["id"])] = item
    modes = {m.strip() for m in args.modes.split(",") if m.strip()}
    sources = []
    seen = set()
    with open(args.answers, encoding="utf-8-sig", newline="") as f:
        for row in csv.DictReader(f):
            key = (str(row["id"]), row["mode"], int(row["run"]))
            if key in seen:
                raise ValueError(f"duplicate source key {key}")
            seen.add(key)
            if row["mode"] not in modes or row.get("answer_status") != "ok" or not row.get("answer"):
                continue
            if str(row["id"]) not in prepared:
                raise ValueError(f"missing prepared item {row['id']}")
            sources.append(row)
    os.makedirs(args.run_dir, exist_ok=True)
    checkpoint = os.path.join(args.run_dir, f"rejudge-{args.tag}.jsonl")
    out = args.out or os.path.join(args.run_dir, f"rejudge-{args.tag}.csv")
    if os.path.exists(checkpoint) and not args.resume:
        raise FileExistsError(f"检查点已存在，续跑请加 --resume: {checkpoint}")
    existing = eval_answer._load_jsonl_latest(checkpoint)
    tasks = []
    for row in sources:
        key = (str(row["id"]), row["mode"], int(row["run"]))
        old = existing.get(key)
        if args.resume and old and old.get("judge_status") == "ok" and old.get("judge_model") == args.judge_model:
            continue
        tasks.append(row)
    print(f"rejudge tag={args.tag} judge={args.judge_model} selected={len(sources)} tasks={len(tasks)} reused={len(sources) - len(tasks)}", flush=True)
    lock = threading.Lock()
    if tasks:
        with open(checkpoint, "a", encoding="utf-8") as sink:
            with concurrent.futures.ThreadPoolExecutor(max_workers=args.workers) as pool:
                futures = {}
                for row in tasks:
                    it = prepared[str(row["id"])]
                    futures[pool.submit(run_rejudge_one, row, it["question"], it.get("gold_text") or "", args.judge_model, args.max_attempts)] = row
                done = 0
                for fut in concurrent.futures.as_completed(futures):
                    result = fut.result()
                    with lock:
                        sink.write(json.dumps(result, ensure_ascii=False) + "\n")
                        sink.flush()
                        existing[(str(result["id"]), result["mode"], int(result["run"]))] = result
                        done += 1
                        if done % 25 == 0 or done == len(tasks):
                            print(f"progress {done}/{len(tasks)}", flush=True)
    rows = sorted(existing.values(), key=lambda r: (str(r["id"]), r["mode"], int(r["run"])))
    # 早期检查点只含评分；按同一键从原回答补回正文，便于盲评且不重呼模型。
    answer_by_key = {(str(r["id"]), r["mode"], int(r["run"])): r for r in sources}
    for row in rows:
        source = answer_by_key.get((str(row["id"]), row["mode"], int(row["run"])))
        if source:
            row.update({"answer_status": "ok", "answer": source["answer"], "answer_chars": len(source["answer"])})
    tmp = out + ".tmp"
    with open(tmp, "w", encoding="utf-8-sig", newline="") as f:
        w = csv.DictWriter(f, fieldnames=FIELDS, extrasaction="ignore")
        w.writeheader()
        w.writerows(rows)
    os.replace(tmp, out)
    print(f"rows={len(rows)} ok={sum(r['judge_status'] == 'ok' for r in rows)} out={out}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
