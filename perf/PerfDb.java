package com.qqai.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.*;
import java.util.*;

final class PerfDb implements AutoCloseable {
    private static final ObjectMapper JSON = new ObjectMapper();
    final Path perf;
    final Connection db;
    final String url;

    PerfDb(String[] args) throws Exception {
        int port = Integer.parseInt(args[0]);
        Path data = Path.of(args[1]);
        perf = Path.of(args[3]);
        require(port > 1024 && port != 3306 && data.endsWith("data")
                && data.getParent().getFileName().toString().matches("perf-mysql-[a-f0-9]{32}"), "Unsafe instance");
        url = "jdbc:mysql://127.0.0.1:" + port + "/qqai_perf?connectTimeout=5000&socketTimeout=60000&serverTimezone=Asia/Shanghai";
        db = DriverManager.getConnection(url, "root", System.getenv("MYSQL_PWD"));
        try (Statement s = db.createStatement(); ResultSet rs = s.executeQuery("SELECT @@port, @@datadir, DATABASE(), @@autocommit")) {
            require(rs.next() && rs.getInt(1) == port && Files.isSameFile(data, Path.of(rs.getString(2)))
                    && "qqai_perf".equals(rs.getString(3)) && rs.getBoolean(4), "Unexpected server");
        }
        emit(Map.of("type","input", "mysql", scalar("SELECT VERSION()"), "rows",num("SELECT COUNT(*) FROM messages"),
                "groups",num("SELECT COUNT(*) FROM chat_groups"), "readStates",num("SELECT COUNT(*) FROM group_read_state"),
                "poolBytes",num("SELECT @@innodb_buffer_pool_size"), "flush",num("SELECT @@innodb_flush_log_at_trx_commit")));
    }
    static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
    static double ms(long start) { return (System.nanoTime()-start)/1e6; }
    static void emit(Object data) throws Exception { System.out.println("SAMPLE " + JSON.writeValueAsString(data)); }
    static String hash(String text) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }
    String scalar(String query) throws SQLException {
        try (Statement s=db.createStatement(); ResultSet r=s.executeQuery(query)) {
            require(r.next(), "Expected a row"); return r.getString(1);
        }
    }
    long num(String query) throws SQLException { return Long.parseLong(scalar(query)); }
    void exec(String sql) throws SQLException {
        try (Statement s=db.createStatement()) { s.execute(sql); }
    }
    @Override public void close() throws SQLException { db.close(); }
}
