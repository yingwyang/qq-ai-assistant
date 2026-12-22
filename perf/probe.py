"""Candidate 1 diagnostic only. No DDL, DML or application changes."""
import sys
from common import ROOT, Monitor, query, save, checksum, io, stats, traffic, after_refresh

original = (ROOT/"perf/baseline-last-recv.sql").read_text(encoding="utf-8").split("SET g.last_recv_ms")[0]
sql = {
    "aggregate":original.replace("UPDATE chat_groups g ",
            "SELECT g.group_id, COALESCE(t.mx, 0) AS n FROM chat_groups g "),
    "latest":"""SELECT g.group_id, COALESCE((
        SELECT m.server_recv_ms FROM messages m
        WHERE m.group_id=g.group_id AND m.archived=0 AND m.deleted=0
        ORDER BY m.server_recv_ms DESC LIMIT 1
    ), 0) AS n FROM chat_groups g"""
}
if sys.argv[1:] == ["forced"]:
    q = sql["latest"]
    sql = {"ordinary":q, "forced":q.replace("FROM messages m", "FROM messages m FORCE INDEX (idx_group_server_time)")}
    assert sql["ordinary"] != sql["forced"]
elif sys.argv[1:] == ["ordered"]:
    # The outer group is constant within the subquery. Spell out both index keys to test
    # whether the optimizer can stop at the first eligible row instead of sorting the group.
    sql["ordered"] = sql.pop("latest").replace("ORDER BY m.server_recv_ms DESC",
                                             "ORDER BY m.group_id DESC, m.server_recv_ms DESC")
control, trial = sql.keys()
assert all(s.startswith("SELECT") and ";" not in s for s in sql.values())
# Synthetic in-memory CTE: no data creation, matches the original archived/deleted filters.
fixture = """WITH chat_groups(group_id) AS (
    SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4 UNION ALL SELECT 5
    UNION ALL SELECT 6 UNION ALL SELECT 6 UNION ALL SELECT 7 UNION ALL SELECT 8
), messages(group_id,server_recv_ms,archived,deleted,recalled) AS (
    SELECT 2,20,0,0,0 UNION ALL SELECT 2,30,0,1,0
    UNION ALL SELECT 3,30,0,0,0 UNION ALL SELECT 3,31,1,0,0
    UNION ALL SELECT 4,40,1,0,0 UNION ALL SELECT 4,41,0,1,0
    UNION ALL SELECT 5,50,0,0,0 UNION ALL SELECT 5,50,0,0,0
    UNION ALL SELECT 6,60,0,0,0 UNION ALL SELECT 6,59,0,0,0
    UNION ALL SELECT 7,70,0,0,1 UNION ALL SELECT 7,69,0,0,0
    UNION ALL SELECT 8,NULL,0,0,0
) """
expected = [(1,0),(2,20),(3,30),(4,0),(5,50),(6,60),(6,60),(7,70),(8,0)]


def pairs(rows):
    return sorted((r["group_id"],int(r["n"])) for r in rows)


def counters():
    return {r["Variable_name"]:int(r["Value"]) for r in query(
        "SHOW SESSION STATUS WHERE Variable_name IN ('Handler_read_key','Handler_read_rnd_next',"
        "'Handler_read_next','Handler_read_prev','Sort_rows')")}


def measure(name):
    start = counters()
    with Monitor() as timer:
        rows = query(sql[name])
    end = counters()
    values = pairs(rows)
    return {**timer.cost, "rows":len(values), "signature":checksum(values), "match":values==stored,
            "counters":{k:end[k]-v for k,v in start.items()}}


initial = io()
stored = pairs(query("SELECT group_id,last_recv_ms n FROM chat_groups"))
evidence = dict(sql=sql, ioBefore=initial, stored=checksum(stored), synthetic={}, runs=[])
for name, statement in sql.items():
    evidence["synthetic"][name] = pairs(query(fixture+statement))
    if evidence["synthetic"][name] != expected:
        raise RuntimeError("edge case mismatch")

for i in range(7):
    order = [control,trial] if i%2 else [trial,control]
    record = {"round":i, "order":order, "trafficBefore":after_refresh()}
    with Monitor() as timer:
        for name in order:
            record[name] = measure(name)
    record.update(timer.cost, trafficAfter=traffic())
    record["deltaMs"] = record[control]["wallMs"]-record[trial]["wallMs"]
    evidence["runs"].append(record)
    save("probe.json", evidence)
    if not all(record[k]["match"] for k in sql):
        raise RuntimeError("result mismatch, stop")
    print(i, order, round(record[control]["wallMs"],3), round(record[trial]["wallMs"],3),flush=True)

evidence["plans"] = {k:list(query("EXPLAIN ANALYZE "+s)[0].values())[0].splitlines() for k,s in sql.items()}
evidence["ioAfter"] = io()
evidence["stable"] = (initial["messages"][1]==evidence["ioAfter"]["messages"][1]
                      and stored == pairs(query("SELECT group_id,last_recv_ms n FROM chat_groups")))
evidence["summary"] = {k:stats([r[k]["wallMs"] for r in evidence["runs"][1:]]) for k in sql}
evidence["summary"]["deltaMs"] = stats([r["deltaMs"] for r in evidence["runs"][1:]])
save("probe.json", evidence)
if not evidence["stable"]:
    raise RuntimeError("input or output changed")
print(evidence["summary"])
