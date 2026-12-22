"""Read-only MySQL helpers. Output aggregates and fingerprints, never message bodies or account IDs."""
import hashlib
import json
import statistics
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "deploy" / "qdrant"))
from import_mysql_vectors import mysql_connect, parse_env
import pymysql

cfg = parse_env(ROOT / "backend" / ".env")
conn = mysql_connect(cfg)
cursor = conn.cursor()
cursor.execute("SET SESSION TRANSACTION READ ONLY")
cursor.execute("SET SESSION MAX_EXECUTION_TIME=12000")


def query(sql, args=None):
    cursor.execute(sql, args)
    return list(cursor.fetchall())


def save(name, obj):
    print("OUT", name, json.dumps(obj, default=str), flush=True)


def checksum(values):
    return hashlib.sha256(json.dumps(values, default=str, sort_keys=True).encode()).hexdigest()


REFRESH_DIGEST = ("DIGEST_TEXT REGEXP '^(UPDATE .chat_groups. .g. (LEFT JOIN .*MAX |"
                  "SET .last_recv_ms. = COALESCE )|REPLACE INTO .group_list_stats. )'")


def traffic():
    return {r["Name"]:int(r["N"]) for r in query("""
        SELECT VARIABLE_NAME AS Name, VARIABLE_VALUE AS N FROM performance_schema.global_status
        WHERE VARIABLE_NAME IN ('Innodb_buffer_pool_reads','Innodb_buffer_pool_read_requests')
        UNION ALL
        SELECT LEFT(DIGEST_TEXT,6),SUM(COUNT_STAR) FROM performance_schema.events_statements_summary_by_digest
        WHERE SCHEMA_NAME=DATABASE() AND """ + REFRESH_DIGEST + " GROUP BY LEFT(DIGEST_TEXT,6)")}


def after_refresh():
    """Use an existing idle gap, without modifying or suspending the scheduler."""
    count = traffic()["REPLAC"]
    for _ in range(120):
        time.sleep(0.1)
        now = traffic()
        if now["REPLAC"] > count:
            return now
    raise RuntimeError("scheduler not active")


def stats(values):
    return dict(median=statistics.median(values), minimum=min(values), maximum=max(values),
                spread=max(values) - min(values))


def io():
    return {row["name"]: [row["reads"], row["writes"]] for row in query("""
        SELECT OBJECT_NAME name, COUNT_READ `reads`, COUNT_WRITE `writes`
        FROM performance_schema.table_io_waits_summary_by_table
        WHERE OBJECT_SCHEMA=DATABASE() AND OBJECT_NAME IN ('messages','group_read_state','chat_groups','group_list_stats')""")}


def describe():
    state = query("""SELECT @@version mysql, @@innodb_buffer_pool_size poolBytes,
        @@transaction_read_only readOnlySession, @@session.time_zone dbZone,
        (SELECT COUNT(*) FROM messages) messages, (SELECT MAX(id) FROM messages) maxId,
        (SELECT COUNT(*) FROM chat_groups) groupRows, (SELECT COUNT(*) FROM group_read_state) readStates,
        (SELECT COUNT(DISTINCT group_id) FROM group_read_state) readGroups,
        (SELECT COUNT(DISTINCT user_id) FROM group_read_state) users""")[0]
    if state["readOnlySession"] != 1:
        raise RuntimeError("read-only session required")
    state.update(python=sys.version, pymysql=".".join(map(str, pymysql.VERSION[:3])),
                 local=time.strftime("%Y-%m-%dT%H:%M:%S%z"),
                 config={k: v for k,v in cfg.items() if k in (
                     "MESSAGES_RECENT_GROUPS_REFRESH_MS", "MESSAGES_RECENT_GROUPS_SNAPSHOT_ENABLED",
                     "KB_NEIGHBOR_BEFORE", "KB_NEIGHBOR_AFTER", "KB_NEIGHBOR_EXPANSION_ENABLED")})
    save(Path(sys.argv[0]).stem + "-input.json", state)


class Monitor:
    """Time boundaries for the independent Windows service counter trace."""
    def __enter__(self):
        self.cost = {"startMs": time.time_ns() // 1000000}
        self.start = time.perf_counter()
        return self

    def __exit__(self, *exc):
        self.cost.update(wallMs=(time.perf_counter() - self.start)*1000, endMs=time.time_ns() // 1000000)


describe()
