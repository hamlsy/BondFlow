package dev.bondflow.seed;

import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import java.util.logging.Logger;

import javax.sql.DataSource;

/** 인자: --trades N, --seed N, --commit HASH, --dry-run(생성과 검증만). 접속 정보는 앱과 같은 환경변수로 받는다. */
public final class SeedMain {

    private SeedMain() {
    }

    public static void main(String[] args) {
        long seed = 42;
        int trades = 100_000;
        String commit = "unknown";
        boolean dryRun = false;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--dry-run" -> dryRun = true;
                case "--trades" -> trades = Integer.parseInt(args[++i]);
                case "--seed" -> seed = Long.parseLong(args[++i]);
                case "--commit" -> commit = args[++i];
                default -> throw new IllegalArgumentException("unknown argument: " + args[i]);
            }
        }
        SeedCalendar calendar = SeedCalendar.load();
        SeedData data = SeedGenerator.generate(new SeedConfig(seed, trades, 100, 2_000), calendar);
        List<String> problems = SeedValidator.validate(data, calendar);
        if (!problems.isEmpty()) {
            problems.stream().limit(20).forEach(System.err::println);
            throw new IllegalStateException(problems.size() + " problems in generated data");
        }
        long sells = data.trades().stream().filter(t -> "SELL".equals(t.side())).count();
        long keys = data.trades().stream().mapToLong(t -> t.portfolioNo() * 100_000L + t.bondNo()).distinct().count();
        System.out.printf("seed=%d trades=%d sells=%d portfolio-bond pairs=%d digest=%s%n", seed, trades, sells, keys,
                data.digest());
        if (dryRun) {
            return;
        }
        if (commit.equals("unknown")) {
            throw new IllegalArgumentException("--commit is required when loading (git rev-parse HEAD)");
        }
        new SeedLoader(new EnvDataSource()).load(data, commit);
        System.out.println("loaded");
    }

    /** 커넥션 풀 없이 환경변수로 접속하는 최소 DataSource. */
    private static final class EnvDataSource implements DataSource {

        @Override
        public Connection getConnection() throws SQLException {
            return DriverManager.getConnection(
                    env("BONDFLOW_DB_URL", "jdbc:oracle:thin:@//localhost:1521/FREEPDB1"),
                    env("BONDFLOW_DB_USER", "bondflow"), env("BONDFLOW_DB_PASSWORD", null));
        }

        private static String env(String name, String fallback) {
            String value = System.getenv(name);
            if (value == null && fallback == null) {
                throw new IllegalStateException(name + " is not set");
            }
            return value == null ? fallback : value;
        }

        @Override
        public Connection getConnection(String username, String password) {
            throw new UnsupportedOperationException();
        }

        @Override
        public PrintWriter getLogWriter() {
            return null;
        }

        @Override
        public void setLogWriter(PrintWriter out) {
        }

        @Override
        public void setLoginTimeout(int seconds) {
        }

        @Override
        public int getLoginTimeout() {
            return 0;
        }

        @Override
        public Logger getParentLogger() {
            return Logger.getGlobal();
        }

        @Override
        public <T> T unwrap(Class<T> type) throws SQLException {
            throw new SQLException("not a wrapper");
        }

        @Override
        public boolean isWrapperFor(Class<?> type) {
            return false;
        }
    }
}
