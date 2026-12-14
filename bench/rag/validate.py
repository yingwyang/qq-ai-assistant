#!/usr/bin/env python3
"""评测集校验：JSON 合法性、id 唯一、gold 消息存在且已索引、题型分布。"""
import argparse
import json
import os
import re
import subprocess
import sys
from collections import Counter

REPO = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
MYSQL = r"D:\Program Files\MySQL\MySQL Server 9.5\bin\mysql.exe"
TYPES = {"fact", "decision", "multi-hop", "file", "timeline"}


def load_env():
    env = {}
    with open(os.path.join(REPO, "backend", ".env"), encoding="utf-8") as f:
        for line in f:
            m = re.match(r"\s*([A-Z_]+)\s*=\s*(.*)", line)
            if m:
                env[m.group(1)] = m.group(2).strip()
    return env


def mysql(sql, env):
    e = dict(os.environ)
    e["MYSQL_PWD"] = env.get("DB_PASSWORD", "")
    proc = subprocess.run(
        [MYSQL, "--host=127.0.0.1", "--user=root", "--default-character-set=utf8mb4",
         "-D", "qq_chat", "-N", "-B", "-e", sql], env=e, capture_output=True)
    if proc.returncode != 0:
        raise RuntimeError(proc.stderr.decode("utf-8", "replace"))
    return proc.stdout.decode("utf-8", "replace").strip()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--file", default=os.path.join(REPO, "bench/rag/questions.jsonl"))
    args = ap.parse_args()
    env = load_env()
    items, errors = [], []
    with open(args.file, encoding="utf-8") as f:
        for n, line in enumerate(f, 1):
            line = line.strip()
            if not line:
                continue
            try:
                items.append(json.loads(line))
            except Exception as e:
                errors.append(f"line {n}: bad json {e}")
    ids = [it.get("id") for it in items]
    dup = [i for i, c in Counter(ids).items() if c > 1]
    if dup:
        errors.append(f"duplicate ids: {dup}")
    questions = Counter(it.get("question", "") for it in items)
    dupq = [q for q, c in questions.items() if c > 1]
    if dupq:
        errors.append(f"duplicate questions: {dupq[:3]}")
    for it in items:
        if not it.get("question") or not it.get("gold_message_ids"):
            errors.append(f"{it.get('id')}: missing question/gold")
        if it.get("type") not in TYPES:
            errors.append(f"{it.get('id')}: unknown type {it.get('type')}")

    all_gold = sorted({int(g) for it in items for g in it.get("gold_message_ids") or []})
    present, indexed = set(), set()
    if all_gold:
        in_list = ",".join(str(x) for x in all_gold)
        rows = mysql(f"SELECT id FROM messages WHERE id IN ({in_list})", env)
        present = {int(x) for x in rows.splitlines() if x.strip()}
        rows = mysql(f"SELECT DISTINCT message_id FROM message_embedding WHERE message_id IN ({in_list})", env)
        indexed = {int(x) for x in rows.splitlines() if x.strip()}
    missing = sorted(set(all_gold) - present)
    unindexed = sorted(set(all_gold) - indexed)
    if missing:
        errors.append(f"gold messages missing: {missing}")
    if unindexed:
        errors.append(f"gold messages not indexed: {unindexed}")

    types = Counter(it.get("type") for it in items)
    print(f"questions={len(items)} gold_ids={len(all_gold)} present={len(present)} indexed={len(indexed)}")
    print("types=" + ", ".join(f"{k}:{v}" for k, v in sorted(types.items())))
    if errors:
        print("ERRORS:")
        for e in errors:
            print(" -", e)
        return 1
    print("OK")
    return 0


if __name__ == "__main__":
    sys.exit(main())
