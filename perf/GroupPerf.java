package com.qqai.service;

import java.nio.file.Files;
import java.sql.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.util.ReflectionTestUtils;
import static com.qqai.service.PerfDb.*;
import static com.qqai.service.RecentGroupStatsService.*;

final class GroupPerf {
    private final PerfDb p;
    private final String original;
    private final TimedJdbc jdbc;
    private final RecentGroupStatsService service;
    private List<List<String>> oracle;

    GroupPerf(PerfDb p) throws Exception {
        this.p = p;
        original = Files.readString(p.perf.resolve("baseline-last-recv.sql")).trim();
        jdbc = new TimedJdbc();
        service = new RecentGroupStatsService(jdbc);
        ReflectionTestUtils.setField(service, "ready", true);
        ReflectionTestUtils.setField(service, "enabled", true);
    }

    private final class TimedJdbc extends JdbcTemplate {
        String first, second;
        int calls;
        double latest, unread;
        TimedJdbc() { super(new SingleConnectionDataSource(p.db, true)); }
        @Override public int update(String sql) {
            require(sql.equals(calls == 0 ? SQL_REFRESH_LAST_RECV : SQL_REFRESH_UNREAD), "Unexpected refresh SQL");
            long start = System.nanoTime();
            int count = super.update(calls == 0 ? first : second);
            if (calls++ == 0) latest = ms(start); else unread = ms(start);
            return count;
        }
    }

    private void invoke(String latest, String unread) {
        jdbc.first = latest;
        jdbc.second = unread;
        jdbc.calls = 0;
        service.refreshScheduled();
        require(jdbc.calls == 2, "Refresh did not complete");
    }

    private List<List<String>> snapshot() {
        return snapshot(false);
    }

    private List<List<String>> snapshot(boolean legacyOrder) {
        List<List<String>> rows = new ArrayList<>();
        String order = legacyOrder ? "group_id,last_recv_ms" : "id";
        rows.addAll(jdbc.query("SELECT group_id,last_recv_ms FROM chat_groups ORDER BY " + order,
                (r,i) -> List.of(r.getString(1),r.getString(2))));
        rows.addAll(jdbc.query("SELECT user_id,group_id,unread_count FROM group_list_stats ORDER BY user_id,group_id",
                (r,i) -> List.of(r.getString(1),r.getString(2),r.getString(3))));
        return rows;
    }

    private void visibility(boolean on) throws SQLException {
        p.exec("SET SESSION optimizer_switch='use_invisible_indexes=" + (on ? "on" : "off") + "'");
    }

    private void run(boolean index) throws Exception {
        String aLatest = index ? SQL_REFRESH_LAST_RECV : original;
        for (String side : List.of("A","B")) {
            if (index) visibility(side.equals("B"));
            for (String sql : List.of(side.equals("A") ? aLatest : SQL_REFRESH_LAST_RECV, SQL_REFRESH_UNREAD)) {
                emit(Map.of("type","plan","side",side,"sql",sql,"plan",p.scalar("EXPLAIN FORMAT=TREE " + sql),
                        "tabular",jdbc.queryForList("EXPLAIN FORMAT=TRADITIONAL " + sql)));
            }
        }
        p.exec("SET timestamp=1797898000");
        p.exec("DELETE FROM group_list_stats");
        p.exec("INSERT INTO group_list_stats SELECT user_id,group_id,0,NOW() FROM group_read_state");
        long expected = p.num("SELECT COUNT(*) FROM chat_groups") + p.num("SELECT COUNT(*) FROM group_read_state");
        long lockWaits = waits();
        for (int round = -1; round <= 10; round++) {
            for (String side : round % 2 == 0 ? List.of("B","A") : List.of("A","B")) {
                boolean a = side.equals("A");
                if (index) visibility(!a);
                p.exec("UPDATE chat_groups SET last_recv_ms=0");
                p.exec("UPDATE group_list_stats SET unread_count=0,refreshed_at='2000-01-01'");
                long t0 = System.currentTimeMillis(), start = System.nanoTime();
                invoke(a ? aLatest : SQL_REFRESH_LAST_RECV, SQL_REFRESH_UNREAD);
                double total = ms(start);
                long t1 = System.currentTimeMillis();
                var rows = snapshot();
                require(p.num("SELECT COUNT(*) FROM group_list_stats WHERE refreshed_at <> NOW()") == 0, "Stale refresh time");
                if (oracle == null) oracle = rows;
                require(rows.size() == expected && oracle.equals(rows), "Snapshot mismatch");
                emit(Map.of("type","refresh","round",round,"side",side,"startMs",t0,"endMs",t1,
                        "latestMs",jdbc.latest,"unreadMs",jdbc.unread,"totalMs",total,
                        "hash",hash(rows.toString()), "rows",rows.size()));
            }
        }
        emit(Map.of("type","checked","unread",p.num("SELECT SUM(unread_count) FROM group_list_stats"),
                "byId",hash(snapshot().toString()), "byGroup",hash(snapshot(true).toString()),
                "zeros",p.num("SELECT COUNT(*) FROM chat_groups WHERE last_recv_ms=0"), "rowLockWaits",waits()-lockWaits));
        p.exec("SET timestamp=0");
        System.out.println("CHECK snapshot equal across 10 pairs");
    }

    private void index() throws Exception {
        p.exec("SET SESSION information_schema_stats_expiry=0");
        require(p.num("SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema=DATABASE()"
                + " AND table_name='messages' AND is_visible='NO'") == 0, "Unexpected invisible index");
        p.exec("ANALYZE TABLE messages");
        long base = p.num("SELECT data_length+index_length FROM information_schema.tables"
                + " WHERE table_schema=DATABASE() AND table_name='messages'");
        p.exec("CREATE TABLE perf_a LIKE messages");
        long t = System.nanoTime();
        p.exec("ALTER TABLE messages ADD INDEX idx_perf_unread(group_id,archived,deleted,server_recv_ms) INVISIBLE");
        double build = ms(t);
        p.exec("ANALYZE TABLE messages");
        long bytes = p.num("SELECT stat_value * @@innodb_page_size FROM mysql.innodb_index_stats"
                + " WHERE database_name=DATABASE() AND table_name='messages' AND index_name='idx_perf_unread' AND stat_name='size'");
        require(bytes > 0 && base > 0, "Missing index statistics");
        emit(Map.of("type","index","baseBytes",base,"indexBytes",bytes,"buildMs",build));
        run(true);
        visibility(false);
        p.exec("CREATE TABLE perf_b LIKE messages");
        p.exec("ALTER TABLE perf_b ALTER INDEX idx_perf_unread VISIBLE");
        p.exec("ALTER TABLE messages DROP INDEX idx_perf_unread");

        // Replay identical rows with the original FULLTEXT and secondary indexes. One commit per message.
        int n = 200, rounds = 36, preload = 50000;
        List<Long> ids = jdbc.queryForList("SELECT id FROM messages ORDER BY id DESC LIMIT " + n*(rounds+1),Long.class);
        Collections.reverse(ids);
        for (String table : List.of("perf_a","perf_b")) {
            int count = jdbc.update("INSERT INTO " + table + " SELECT * FROM messages WHERE id < ? ORDER BY id DESC LIMIT " + preload,
                    new Object[]{ids.get(0)});
            require(count == preload, "Insufficient preload");
        }
        long waits = waits();
        for (int round=0; round<=rounds; round++) {
            for (String side : round%2 == 0 ? List.of("B","A") : List.of("A","B")) {
                String table = side.equals("A") ? "perf_a" : "perf_b";
                double[] times = new double[n];
                try (PreparedStatement s = p.db.prepareStatement("INSERT INTO " + table + " SELECT * FROM messages WHERE id=?")) {
                    long t0 = System.currentTimeMillis();
                    for (int i=0; i<n; i++) {
                        s.setLong(1,ids.get(round*n+i));
                        t = System.nanoTime();
                        require(s.executeUpdate() == 1, "Insert failed");
                        times[i] = ms(t);
                    }
                    emit(Map.of("type","insert","round",round,"side",side,"timesMs",times,
                            "startMs",t0,"endMs",System.currentTimeMillis()));
                }
            }
        }
        for (String table : List.of("perf_a","perf_b")) {
            require(p.num("SELECT COUNT(*) FROM " + table) == preload + ids.size(), "Wrong insert count");
        }
        emit(Map.of("type","writes","preload",preload,"countPerSide",ids.size(),"rowLockWaits",waits()-waits));
        System.out.println("CHECK inserts completed");
    }

    private long waits() throws SQLException {
        return p.num("SELECT variable_value FROM performance_schema.global_status WHERE variable_name='Innodb_row_lock_waits'");
    }

    private void boundaries() throws Exception {
        p.exec("CREATE TEMPORARY TABLE chat_groups(id INT AUTO_INCREMENT PRIMARY KEY,group_id VARCHAR(8),last_recv_ms BIGINT)");
        p.exec("CREATE TEMPORARY TABLE messages(id BIGINT PRIMARY KEY,group_id VARCHAR(8),archived INT,deleted INT,recalled INT,server_recv_ms BIGINT,KEY(group_id,server_recv_ms))");
        p.exec("CREATE TEMPORARY TABLE group_read_state(user_id BIGINT,group_id VARCHAR(8),last_read_time DATETIME(3))");
        p.exec("CREATE TEMPORARY TABLE group_list_stats(user_id BIGINT,group_id VARCHAR(8),unread_count INT,refreshed_at DATETIME,PRIMARY KEY(user_id,group_id))");
        p.exec("INSERT INTO messages VALUES (1,'a',0,0,0,1000000),(2,'a',0,0,0,1000001),(3,'a',0,0,1,1000001),"
                + "(4,'a',1,0,0,1000002),(5,'a',0,1,0,1000003),(6,'b',0,1,0,1000002),(7,'c',0,0,0,1)");
        p.exec("INSERT INTO chat_groups(group_id,last_recv_ms) VALUES ('a',9),('a',9),('b',9),('c',9),('d',9)");
        p.exec("INSERT INTO group_read_state VALUES (1,'a',FROM_UNIXTIME(1000)),(2,'a',FROM_UNIXTIME(1000.001)),(2,'d',FROM_UNIXTIME(1000))");
        for (String sql : List.of(original, SQL_REFRESH_LAST_RECV)) {
            p.exec("UPDATE chat_groups SET last_recv_ms=9");
            p.exec("DELETE FROM group_list_stats");
            invoke(sql,SQL_REFRESH_UNREAD);
            require(snapshot().equals(List.of(List.of("a","1000001"),List.of("a","1000001"),List.of("b","0"),
                    List.of("c","1"), List.of("d","0"),List.of("1","a","2"),List.of("2","a","0"),
                    List.of("2","d","0"))), "MySQL boundary mismatch");
        }
        emit(Map.of("type","boundaries","passed",true));
    }

    public static void main(String[] args) throws Exception {
        try (PerfDb p = new PerfDb(args)) {
            GroupPerf g = new GroupPerf(p);
            if (args[2].equals("groups")) g.run(false);
            else if (args[2].equals("index")) g.index();
            else throw new IllegalArgumentException();
            g.boundaries();
        }
    }
}
