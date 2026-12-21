import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import org.flywaydb.core.Flyway;

// Launched with only the candidate's database libraries. Never start Spring or its listeners.
class P4FlywayDrill {
    public static void main(String[] args) throws Exception {
        int port = Integer.parseInt(args[0]);
        if (port < 1024 || port == 3306) throw new IllegalArgumentException("Unexpected drill port");
        String url = "jdbc:mysql://127.0.0.1:" + port + "/qqai_p4_drill?connectTimeout=5000";
        String password = System.getenv("MYSQL_PWD");
        try (var db = DriverManager.getConnection(url, "root", password);
             var stmt = db.createStatement();
             var rs = stmt.executeQuery("SELECT @@datadir, @@port")) {
            if (!rs.next() || rs.getInt(2) != port ||
                    !Files.isSameFile(Path.of(rs.getString(1)), Path.of(args[1]))) {
                throw new IllegalStateException("Unexpected MySQL instance");
            }
        }
        var flyway = Flyway.configure().dataSource(url, "root", password)
                .locations("filesystem:" + args[2].replace('\\', '/')).cleanDisabled(true).load();
        var pending = flyway.info().pending();
        if (pending.length != 1 || !"10".equals(pending[0].getVersion().toString()) ||
                !"V10__retire_message_embedding_vector.sql".equals(pending[0].getScript())) {
            throw new IllegalStateException("Expected exactly the P4 migration");
        }
        if (flyway.migrate().migrationsExecuted != 1) throw new IllegalStateException("V10 not applied");
        flyway.validate();
        if (flyway.migrate().migrationsExecuted != 0) throw new IllegalStateException("Non-idempotent migration");
    }
}
