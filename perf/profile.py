"""Read-only diagnostic replay of the two source SELECTs. No UPDATE/REPLACE runs here."""
import re
import time
from common import ROOT, Monitor, query, save, checksum, io, stats, traffic, after_refresh

source = (ROOT / "backend/src/main/java/com/qqai/service/RecentGroupStatsService.java").read_text(encoding="utf-8")


def const(name):
    block = source.split("String SQL_REFRESH_" + name + " =", 1)[1].split(";", 1)[0]
    return "".join(re.findall(r'"([^"]*)"', block))


update = const("LAST_RECV")
prefix = "UPDATE chat_groups g SET last_recv_ms = "
if update.startswith(prefix):
    last = "SELECT g.group_id, " + update[len(prefix):] + " AS n FROM chat_groups g"
else:
    last = update.split("SET g.last_recv_ms")[0].replace(
        "UPDATE chat_groups g ", "SELECT g.group_id, COALESCE(t.mx, 0) AS n FROM chat_groups g ")
unread = const("UNREAD").split("SELECT s.user_id", 1)
unread = "SELECT s.user_id" + unread[1].replace("COUNT(m.id), NOW()", "COUNT(m.id) AS n")
sql = dict(last=last, unread=unread)
if not all(s.startswith("SELECT") and ";" not in s for s in sql.values()):
    raise ValueError("read projection no longer matches source")
save("read-projections.json", sql)


def status():
    return {r["Variable_name"]:int(r["Value"]) for r in query(
        "SHOW SESSION STATUS WHERE Variable_name IN ('Handler_read_key','Handler_read_rnd_next',"
        "'Handler_read_first','Handler_read_next','Handler_read_prev','Handler_read_rnd','Sort_rows')")}


def signature(rows):
    return checksum(sorted((str(r.get("user_id","")), r["group_id"], int(r["n"])) for r in rows))


def timed(statement, expected, params=None):
    start = status()
    with Monitor() as clock:
        rows = query(statement, params)
    end = status()
    value = signature(rows)
    result = dict(**clock.cost, rows=len(rows), total=sum(int(r["n"]) for r in rows), signature=value,
                  match=value == expected, counters={k:end[k]-v for k,v in start.items()})
    if not result["match"]:
        save("mismatch.json", result)
        raise RuntimeError("calculation differs from stored values; check concurrent writers")
    return result


before = io()
expected = {
    "last":query("SELECT group_id,last_recv_ms n FROM chat_groups"),
    "unread":query("SELECT s.user_id, s.group_id, t.unread_count n FROM group_read_state s "
                   "LEFT JOIN group_list_stats t ON t.user_id=s.user_id AND t.group_id=s.group_id")
}
keys = {k:signature(rows) for k,rows in expected.items()}
indexes = query("""SELECT INDEX_NAME idx, GROUP_CONCAT(COLUMN_NAME ORDER BY SEQ_IN_INDEX) cols
    FROM information_schema.statistics WHERE table_schema=database() AND table_name='messages'
    AND INDEX_NAME IN ('idx_group_time','idx_group_server_time','idx_archived')
    GROUP BY INDEX_NAME""")
result = dict(ioBefore=before, indexes=indexes, runs=[], plans={})
# Same constraints and aggregation. Exclude writes, refreshed_at and JDBC object mapping.
for i in range(5):
    sample = {"round":i, "trafficBefore":after_refresh()}
    for key in (("last","unread") if i % 2 == 0 else ("unread","last")):
        sample[key] = timed(sql[key], keys[key])
    sample["trafficAfter"] = traffic()
    result["runs"].append(sample)
    save("diagnosis.json", result)
    time.sleep(0.35)

for k,q in sql.items():
    result["plans"][k] = list(query("EXPLAIN ANALYZE " + q)[0].values())[0].splitlines()
save("diagnosis.json", result)

# How far from the end of each group's timeline is its existing last valid timestamp?
# Count records on or after that timestamp, including ties, plus all rows for no valid timestamp.
result["tail"] = query("""
    SELECT COUNT(*) groupRows, SUM(n=0) emptyGroups, SUM(latest=0) zeroTimes, SUM(n) joinedRows,
           SUM(atOrAfter) atOrAfter, MAX(atOrAfter) longestTail FROM (
        SELECT g.id, g.last_recv_ms latest, COUNT(m.id) n,
               SUM(IF(m.id IS NOT NULL AND (COALESCE(g.last_recv_ms,0)=0
                     OR m.server_recv_ms>=g.last_recv_ms),1,0)) atOrAfter
        FROM chat_groups g LEFT JOIN messages m ON m.group_id=g.group_id
        GROUP BY g.id, g.last_recv_ms
    ) x""")[0]

# Diagnostic counterfactual: narrow the input group set without changing the aggregation.
# Never persist any IDs. Select the largest group with a read-state row and a smaller one.
sizes = query("""SELECT m.group_id, COUNT(*) n FROM messages m
    WHERE m.group_id IN (SELECT group_id FROM group_read_state)
    GROUP BY m.group_id ORDER BY n DESC, group_id""")
result["distribution"] = dict(groups=len(sizes), total=sum(r["n"] for r in sizes),
                              sizes=[r["n"] for r in sizes])
result["scale"] = []
for item in [sizes[0], min(sizes, key=lambda r: abs(r["n"]-sizes[0]["n"]/5))]:
    group = item["group_id"]
    targets = {k:[v for v in rows if v["group_id"]==group] for k,rows in expected.items()}
    subset = {
        "last": last + " WHERE g.group_id=%s",
        "unread": unread.replace("GROUP BY s.user_id", "WHERE s.group_id=%s GROUP BY s.user_id")
    }
    sample = dict(groupRows=item["n"], readStates=len(targets["unread"]), runs=[])
    for i in range(4):
        row = {"trafficBefore":after_refresh()}
        row.update({k:timed(q, signature(targets[k]), (group,)) for k,q in subset.items()})
        row["trafficAfter"] = traffic()
        sample["runs"].append(row)
    result["scale"].append(sample)
    save("diagnosis.json", result)

result["ioAfter"] = io()
result["stableInputs"] = all(before[k][1]==result["ioAfter"][k][1] for k in ("messages","group_read_state"))
save("diagnosis.json", result)
if not result["stableInputs"]:
    raise RuntimeError("input write detected")
for k in sql:
    print(k, stats([r[k]["wallMs"] for r in result["runs"][1:]]))
