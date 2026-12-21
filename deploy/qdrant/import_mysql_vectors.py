#!/usr/bin/env python3
"""Import existing MySQL message_embedding rows into a Qdrant collection."""

from __future__ import annotations

import argparse
import json
import math
import sys
import time
import uuid
from datetime import datetime, timedelta, timezone
from pathlib import Path
from urllib.request import Request, urlopen

import pymysql
from qdrant_client import QdrantClient, models


SHANGHAI = timezone(timedelta(hours=8))


def parse_env(path: Path) -> dict[str, str]:
    values: dict[str, str] = {}
    if not path.exists():
        return values
    for raw in path.read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        value = value.strip()
        if len(value) >= 2 and value[0] == value[-1] and value[0] in {"'", '"'}:
            value = value[1:-1]
        values[key.strip()] = value
    return values


def mysql_connect(env: dict[str, str]):
    db_url = env.get("DB_URL", "")
    database = "qq_chat"
    base_url = db_url.split("?", 1)[0]
    if "/" in base_url:
        database = base_url.rsplit("/", 1)[-1] or database
    return pymysql.connect(
        host="127.0.0.1",
        port=3306,
        user=env.get("DB_USERNAME") or "root",
        password=env.get("DB_PASSWORD", ""),
        database=database,
        charset="utf8mb4",
        cursorclass=pymysql.cursors.DictCursor,
        autocommit=True,
        read_timeout=120,
    )


def has_vector_column(conn) -> bool:
    with conn.cursor() as cur:
        cur.execute("""
            SELECT COUNT(*) AS total
            FROM information_schema.columns
            WHERE table_schema = DATABASE() AND table_name = 'message_embedding'
              AND column_name = 'vector'
        """)
        return int(cur.fetchone()["total"]) > 0


def ensure_collection(client: QdrantClient, name: str, dim: int, recreate: bool) -> None:
    if client.collection_exists(name):
        if recreate:
            client.delete_collection(name)
        else:
            info = client.get_collection(name)
            vectors = info.config.params.vectors
            size = getattr(vectors, "size", None)
            if size is not None and int(size) != dim:
                raise RuntimeError(f"collection {name} dim={size}, expected {dim}")
            print(f"collection exists: {name}")
            return
    client.create_collection(
        collection_name=name,
        vectors_config=models.VectorParams(size=dim, distance=models.Distance.COSINE),
        hnsw_config=models.HnswConfigDiff(m=16, ef_construct=100, full_scan_threshold=10_000),
        on_disk_payload=True,
    )
    print(f"collection created: {name}")


def ensure_indexes(client: QdrantClient, name: str) -> None:
    indexes = {
        "embedding_id": models.PayloadSchemaType.INTEGER,
        "group_id": models.PayloadSchemaType.KEYWORD,
        "self_qq": models.PayloadSchemaType.KEYWORD,
        "message_db_id": models.PayloadSchemaType.INTEGER,
        "send_time_epoch": models.PayloadSchemaType.INTEGER,
        "model_version": models.PayloadSchemaType.KEYWORD,
        "content_hash": models.PayloadSchemaType.KEYWORD,
    }
    for field, schema in indexes.items():
        client.create_payload_index(name, field_name=field, field_schema=schema, wait=True)
    print(f"payload indexes ready: {len(indexes)}")


def ensure_alias(client: QdrantClient, collection: str, alias: str) -> None:
    for item in client.get_aliases().aliases:
        if item.alias_name == alias and item.collection_name == collection:
            print(f"alias already points to collection: {alias} -> {collection}")
            return
    operations = []
    for item in client.get_aliases().aliases:
        if item.alias_name == alias:
            operations.append(models.DeleteAliasOperation(
                delete_alias=models.DeleteAlias(alias_name=alias)
            ))
    operations.append(models.CreateAliasOperation(
        create_alias=models.CreateAlias(collection_name=collection, alias_name=alias)
    ))
    client.update_collection_aliases(operations)
    print(f"alias updated: {alias} -> {collection}")


def max_embedding_id(conn) -> int:
    with conn.cursor() as cur:
        cur.execute("SELECT COALESCE(MAX(id), 0) AS max_id FROM message_embedding")
        return int(cur.fetchone()["max_id"])


def fetch_batch(conn, after_id: int, max_id: int, batch_size: int, model: str, dim: int,
                include_vector: bool):
    vector_column = ", e.vector" if include_vector else ""
    sql = f"""
        SELECT e.id, e.message_id, e.group_id, e.chunk_index, e.chunk_text,
               e.model, e.dim, e.content_hash{vector_column},
               m.message_id AS platform_message_id, m.self_qq, m.send_time
        FROM message_embedding e
        JOIN messages m ON m.id = e.message_id
        WHERE e.id > %s AND e.id <= %s
          AND m.deleted = 0 AND m.recalled = 0 AND m.archived = 0
          AND e.model = %s AND e.dim = %s
        ORDER BY e.id ASC
        LIMIT %s
    """
    with conn.cursor() as cur:
        cur.execute(sql, (after_id, max_id, model, dim, batch_size))
        return cur.fetchall()


def source_count(conn, max_id: int, model: str, dim: int) -> int:
    sql = """
        SELECT COUNT(*) AS total
        FROM message_embedding e
        JOIN messages m ON m.id = e.message_id
        WHERE e.id <= %s AND m.deleted = 0 AND m.recalled = 0 AND m.archived = 0
          AND e.model = %s AND e.dim = %s
    """
    with conn.cursor() as cur:
        cur.execute(sql, (max_id, model, dim))
        return int(cur.fetchone()["total"])


def source_group_counts(conn, max_id: int, model: str, dim: int) -> dict[str, int]:
    sql = """
        SELECT e.group_id, COUNT(*) AS total
        FROM message_embedding e
        JOIN messages m ON m.id = e.message_id
        WHERE e.id <= %s AND m.deleted = 0 AND m.recalled = 0 AND m.archived = 0
          AND e.model = %s AND e.dim = %s
        GROUP BY e.group_id
    """
    with conn.cursor() as cur:
        cur.execute(sql, (max_id, model, dim))
        return {str(row["group_id"]): int(row["total"]) for row in cur.fetchall()}


def source_account_counts(conn, max_id: int, model: str, dim: int) -> dict[str, int]:
    sql = """
        SELECT COALESCE(m.self_qq, '') AS self_qq, COUNT(*) AS total
        FROM message_embedding e
        JOIN messages m ON m.id = e.message_id
        WHERE e.id <= %s AND m.deleted = 0 AND m.recalled = 0 AND m.archived = 0
          AND e.model = %s AND e.dim = %s
        GROUP BY COALESCE(m.self_qq, '')
    """
    with conn.cursor() as cur:
        cur.execute(sql, (max_id, model, dim))
        return {str(row["self_qq"]): int(row["total"]) for row in cur.fetchall()}


def point_id(message_id: int, chunk_index: int) -> str:
    return str(uuid.uuid5(uuid.NAMESPACE_URL, f"qqai:message:{message_id}:chunk:{chunk_index}"))


def to_point(row, model_version: str, vector: list[float] | None = None) -> models.PointStruct:
    if vector is None:
        vector = json.loads(row["vector"])
    if not isinstance(vector, list) or len(vector) != int(row["dim"]):
        raise ValueError(f"invalid vector at embedding id={row['id']}")
    if any(not isinstance(value, (int, float)) or not math.isfinite(value) for value in vector):
        raise ValueError(f"non-finite vector value at embedding id={row['id']}")
    send_time = row["send_time"]
    epoch = int(send_time.replace(tzinfo=SHANGHAI).timestamp()) if send_time else 0
    payload = {
        "embedding_id": int(row["id"]),
        "message_db_id": int(row["message_id"]),
        "platform_message_id": str(row["platform_message_id"] or ""),
        "group_id": str(row["group_id"]),
        "self_qq": str(row["self_qq"] or ""),
        "chunk_index": int(row["chunk_index"]),
        "chunk_text": row["chunk_text"] or "",
        "content_hash": row["content_hash"] or "",
        "model": row["model"],
        "model_version": model_version,
        "send_time_epoch": epoch,
    }
    return models.PointStruct(
        id=point_id(int(row["message_id"]), int(row["chunk_index"])),
        vector=vector,
        payload=payload,
    )


def embedding_request(url: str, model: str, texts: list[str], dim: int, timeout: int) -> list[list[float]]:
    body = json.dumps({"input": texts, "model": model}, ensure_ascii=False).encode("utf-8")
    request = Request(url.rstrip("/") + "/embeddings", data=body, method="POST",
                      headers={"Content-Type": "application/json"})
    with urlopen(request, timeout=timeout) as response:
        payload = json.loads(response.read().decode("utf-8"))
    data = payload.get("data")
    if not isinstance(data, list) or len(data) != len(texts):
        raise RuntimeError(f"embedding response count mismatch: expected={len(texts)} actual={len(data or [])}")
    ordered = sorted(data, key=lambda item: int(item.get("index", 0)))
    vectors: list[list[float]] = []
    for item in ordered:
        vector = item.get("embedding")
        if not isinstance(vector, list) or len(vector) != dim:
            actual = len(vector) if isinstance(vector, list) else 0
            raise RuntimeError(f"embedding dimension mismatch: expected={dim} actual={actual}")
        values = [float(value) for value in vector]
        if any(not math.isfinite(value) for value in values):
            raise RuntimeError("embedding returned non-finite values")
        vectors.append(values)
    return vectors


def embed_texts(url: str, model: str, texts: list[str], dim: int,
                batch_size: int = 64, timeout: int = 120) -> list[list[float]]:
    size = max(1, min(batch_size, 64))
    vectors: list[list[float]] = []
    for start in range(0, len(texts), size):
        batch = texts[start:start + size]
        for attempt in range(1, 4):
            try:
                vectors.extend(embedding_request(url, model, batch, dim, timeout))
                break
            except Exception:
                if attempt == 3:
                    raise
                time.sleep(2 ** attempt)
    return vectors


def upsert_with_retry(client: QdrantClient, collection: str, points: list[models.PointStruct]) -> None:
    for attempt in range(1, 4):
        try:
            client.upsert(collection_name=collection, points=points, wait=True)
            return
        except Exception:
            if attempt == 3:
                raise
            time.sleep(2 ** attempt)


def save_checkpoint(path: Path, data: dict) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_suffix(path.suffix + ".tmp")
    tmp.write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding="utf-8")
    tmp.replace(path)


def load_checkpoint(path: Path) -> dict | None:
    if not path.exists():
        return None
    return json.loads(path.read_text(encoding="utf-8"))


def reconcile(client: QdrantClient, conn, collection: str,
              max_id: int, model: str, dim: int) -> bool:
    expected = source_count(conn, max_id, model, dim)
    cutoff_filter = models.Filter(must=[
        models.FieldCondition(key="embedding_id", range=models.Range(lte=max_id))
    ])
    actual = int(client.count(collection, count_filter=cutoff_filter, exact=True).count)
    print(f"reconcile total: mysql={expected} qdrant={actual}")
    if expected != actual:
        print("reconcile failed: total mismatch", file=sys.stderr)
        return False

    failures = 0
    for group_id, group_expected in sorted(source_group_counts(conn, max_id, model, dim).items()):
        group_actual = int(client.count(
            collection,
            count_filter=models.Filter(must=[
                models.FieldCondition(key="embedding_id", range=models.Range(lte=max_id)),
                models.FieldCondition(key="group_id", match=models.MatchValue(value=group_id))
            ]),
            exact=True,
        ).count)
        if group_expected != group_actual:
            failures += 1
            print(f"reconcile failed group={group_id} mysql={group_expected} qdrant={group_actual}",
                  file=sys.stderr)
    if failures:
        return False
    print("reconcile group counts: ok")

    for self_qq, account_expected in sorted(source_account_counts(conn, max_id, model, dim).items()):
        account_actual = int(client.count(
            collection,
            count_filter=models.Filter(must=[
                models.FieldCondition(key="embedding_id", range=models.Range(lte=max_id)),
                models.FieldCondition(key="self_qq", match=models.MatchValue(value=self_qq))
            ]),
            exact=True,
        ).count)
        if account_expected != account_actual:
            failures += 1
            print(f"reconcile failed self_qq={self_qq} mysql={account_expected} qdrant={account_actual}",
                  file=sys.stderr)
    if failures:
        return False
    print("reconcile account counts: ok")
    return True


def validate_existing(client, conn, args, max_id: int, checkpoint: dict | None) -> int:
    """Only read existing resources, even if the collection or alias is missing."""
    if not client.collection_exists(args.collection):
        print("validation failed: missing collection", file=sys.stderr)
        return 2
    vectors = client.get_collection(args.collection).config.params.vectors
    if getattr(vectors, "size", None) != args.dim:
        print("validation failed: unexpected vector dimensions", file=sys.stderr)
        return 2
    target = next((a.collection_name for a in client.get_aliases().aliases if a.alias_name == args.alias), None)
    if target != args.collection:
        print("validation failed: alias target mismatch", file=sys.stderr)
        return 2
    if args.validate_current:
        expected = source_count(conn, max_id, args.model, args.dim)
        if expected <= 0 or client.count(args.collection, exact=True).count != expected:
            print("validation failed: empty source or unexpected full collection count", file=sys.stderr)
            return 2
    elif checkpoint and checkpoint.get("collection") == args.collection:
        max_id = int(checkpoint.get("max_id", max_id))
    return 0 if reconcile(client, conn, args.collection, max_id, args.model, args.dim) else 2


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--repo-root", type=Path, default=Path(__file__).resolve().parents[2])
    parser.add_argument("--env-file", type=Path)
    parser.add_argument("--runtime-dir", type=Path,
                        default=Path("D:/ai/Documents/qq-web/qdrant-runtime"))
    parser.add_argument("--collection", default="qqai_messages_v1_512_cosine")
    parser.add_argument("--alias", default="qqai_messages_current")
    parser.add_argument("--model", default="BAAI/bge-small-zh-v1.5")
    parser.add_argument("--model-version", required=True)
    parser.add_argument("--dim", type=int, default=512)
    parser.add_argument("--batch-size", type=int, default=256)
    parser.add_argument("--limit", type=int, default=0)
    parser.add_argument("--recreate", action="store_true")
    parser.add_argument("--allow-live-recreate", action="store_true")
    parser.add_argument("--reset-checkpoint", action="store_true")
    parser.add_argument("--validate-only", action="store_true")
    parser.add_argument("--validate-current", action="store_true")
    parser.add_argument("--source", choices=("auto", "mysql", "reembed"), default="auto")
    parser.add_argument("--embedding-url", default="http://127.0.0.1:8099/v1")
    parser.add_argument("--embedding-timeout-seconds", type=int, default=120)
    args = parser.parse_args()
    if args.validate_current and not args.validate_only:
        parser.error("--validate-current requires --validate-only")
    if args.validate_only and (args.recreate or args.reset_checkpoint):
        parser.error("validation is incompatible with recreation and checkpoint reset")

    env_file = args.env_file or args.repo_root / "backend" / ".env"
    db_env = parse_env(env_file)
    qdrant_env = parse_env(args.runtime_dir / "qdrant.env")
    api_key = qdrant_env.get("QDRANT_API_KEY")
    if not api_key:
        raise RuntimeError("QDRANT_API_KEY missing from qdrant.env")

    client = QdrantClient(url="http://127.0.0.1:6333", api_key=api_key, timeout=120)
    conn = mysql_connect(db_env)
    try:
        vector_column = has_vector_column(conn)
        if args.source == "mysql" and not vector_column:
            raise RuntimeError("--source=mysql requested but message_embedding.vector does not exist")
        source = ("mysql" if vector_column else "reembed") if args.source == "auto" else args.source
        if args.recreate and not args.allow_live_recreate:
            current_alias_target = next((item.collection_name for item in client.get_aliases().aliases
                                         if item.alias_name == args.alias), None)
            if current_alias_target == args.collection:
                raise RuntimeError("refusing to recreate the live alias target; use a new collection name")
        print(f"vector source: {source}")
        run_max_id = max_embedding_id(conn)
        checkpoint_suffix = "" if source == "mysql" else "-reembed"
        checkpoint_path = args.runtime_dir / f"import-checkpoint-{args.collection}{checkpoint_suffix}.json"
        checkpoint = None if args.validate_current else load_checkpoint(checkpoint_path)

        if args.validate_only:
            return validate_existing(client, conn, args, run_max_id, checkpoint)

        ensure_collection(client, args.collection, args.dim, args.recreate)
        ensure_indexes(client, args.collection)
        if args.reset_checkpoint and checkpoint_path.exists():
            checkpoint_path.unlink()
            checkpoint = None
        if checkpoint and checkpoint.get("collection") == args.collection:
            last_id = int(checkpoint.get("last_id", 0))
            imported = int(checkpoint.get("imported", 0))
            skipped = int(checkpoint.get("skipped", 0))
            print(f"resume checkpoint: last_id={last_id} imported={imported}")
        else:
            last_id, imported, skipped = 0, 0, 0
        target_max_id = run_max_id
        limit_remaining = args.limit if args.limit > 0 else None

        while True:
            rows = fetch_batch(conn, last_id, target_max_id, args.batch_size, args.model, args.dim,
                               include_vector=source == "mysql")
            if not rows:
                break
            points = []
            point_row_ids = []
            vectors: list[list[float] | None] = [None] * len(rows)
            if source == "reembed":
                valid_indexes = [index for index, row in enumerate(rows)
                                 if str(row.get("chunk_text") or "").strip()]
                embedded = embed_texts(
                    args.embedding_url, args.model,
                    [str(rows[index]["chunk_text"]) for index in valid_indexes],
                    args.dim, args.batch_size, args.embedding_timeout_seconds,
                )
                for index, vector in zip(valid_indexes, embedded, strict=True):
                    vectors[index] = vector
            for index, row in enumerate(rows):
                try:
                    points.append(to_point(row, args.model_version, vectors[index]))
                    point_row_ids.append(int(row["id"]))
                except Exception as exc:
                    skipped += 1
                    print(f"skip embedding id={row.get('id')}: {exc}", file=sys.stderr)
            if limit_remaining is not None and len(points) > limit_remaining:
                points = points[:limit_remaining]
                point_row_ids = point_row_ids[:limit_remaining]
            if points:
                upsert_with_retry(client, args.collection, points)
                imported += len(points)
                if limit_remaining is not None:
                    limit_remaining -= len(points)
            last_id = point_row_ids[-1] if (limit_remaining is not None and point_row_ids) else int(rows[-1]["id"])
            save_checkpoint(checkpoint_path, {
                "collection": args.collection,
                "last_id": last_id,
                "max_id": target_max_id,
                "imported": imported,
                "skipped": skipped,
                "source": source,
                "updated_at": datetime.now(tz=SHANGHAI).isoformat(),
            })
            print(f"batch imported: last_id={last_id} total={imported} skipped={skipped}")
            if limit_remaining is not None and limit_remaining <= 0:
                break

        if args.limit > 0:
            print("limited import complete; alias unchanged and full reconciliation skipped")
            return 0
        ensure_alias(client, args.collection, args.alias)
        ok = reconcile(client, conn, args.collection, target_max_id, args.model, args.dim)
        return 0 if ok else 2
    finally:
        conn.close()


if __name__ == "__main__":
    raise SystemExit(main())
