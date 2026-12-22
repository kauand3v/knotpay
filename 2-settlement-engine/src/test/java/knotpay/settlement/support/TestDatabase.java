package knotpay.settlement.support;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HexFormat;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Provides a real PostgreSQL 16 database for integration tests.
 *
 * <p>Source of the server, in order:
 * <ol>
 *   <li>{@code KNOTPAY_TEST_DB_URL} (+ {@code KNOTPAY_TEST_DB_USER}, {@code KNOTPAY_TEST_DB_PASSWORD}):
 *       a superuser connection to a <b>throwaway</b> PostgreSQL server.</li>
 *   <li>Otherwise Testcontainers ({@code postgres:16-alpine}), if Docker is available.</li>
 * </ol>
 * If neither is available the tests fail loudly instead of being skipped. Run unit tests only with
 * {@code mvn test -DexcludedGroups=postgres}.
 *
 * <p>Each JVM creates a fresh database, runs the same bootstrap script as Docker Compose
 * ({@code db/bootstrap/01-roles-and-schema.sql}), sets test-only passwords, and drops the database
 * on exit. Flyway then migrates it as {@code knotpay_migrator}; the application connects as
 * {@code knotpay_app}, exactly as in local runs.
 */
public final class TestDatabase {

    public static final String MIGRATOR_USER = "knotpay_migrator";
    public static final String MIGRATOR_PASSWORD = "migrator-test-only";
    public static final String APP_USER = "knotpay_app";
    public static final String APP_PASSWORD = "app-test-only";

    private static final Pattern JDBC_URL = Pattern.compile("^(jdbc:postgresql://[^/]+/)([^?]*)(\\?.*)?$");

    private static TestDatabase instance;

    private final String adminUrl;
    private final String adminUser;
    private final String adminPassword;
    private final String databaseName;
    private final String databaseUrl;
    private final String source;

    private TestDatabase(String adminUrl, String adminUser, String adminPassword, String source) {
        this.adminUrl = adminUrl;
        this.adminUser = adminUser;
        this.adminPassword = adminPassword;
        this.source = source;
        this.databaseName = "knotpay_it_" + HexFormat.of().toHexDigits(ThreadLocalRandom.current().nextLong());
        Matcher m = JDBC_URL.matcher(adminUrl);
        if (!m.matches()) {
            throw new IllegalStateException("Unsupported PostgreSQL JDBC URL format for tests");
        }
        this.databaseUrl = m.group(1) + databaseName + "?currentSchema=knotpay";
    }

    public static synchronized TestDatabase get() {
        if (instance == null) {
            instance = create();
            instance.initialise();
        }
        return instance;
    }

    /** Another empty, bootstrapped database on the same server, for tests that must not share data. */
    public static TestDatabase fresh() {
        TestDatabase shared = get();
        TestDatabase db = new TestDatabase(shared.adminUrl, shared.adminUser, shared.adminPassword, shared.source);
        db.initialise();
        return db;
    }

    private static TestDatabase create() {
        String url = System.getenv("KNOTPAY_TEST_DB_URL");
        if (url != null && !url.isBlank()) {
            return new TestDatabase(url, System.getenv("KNOTPAY_TEST_DB_USER"),
                    System.getenv("KNOTPAY_TEST_DB_PASSWORD"), "external server (KNOTPAY_TEST_DB_URL)");
        }
        if (!DockerClientFactory.instance().isDockerAvailable()) {
            throw new IllegalStateException("""
                    PostgreSQL integration tests need a real PostgreSQL 16 server.
                    Either start Docker (Testcontainers will run postgres:16-alpine), or set
                    KNOTPAY_TEST_DB_URL / KNOTPAY_TEST_DB_USER / KNOTPAY_TEST_DB_PASSWORD to a
                    superuser connection on a throwaway server.
                    To run only unit tests: mvn test -DexcludedGroups=postgres""");
        }
        PostgreSQLContainer container = new PostgreSQLContainer("postgres:16-alpine");
        container.start();
        Runtime.getRuntime().addShutdownHook(new Thread(container::stop));
        return new TestDatabase(container.getJdbcUrl(), container.getUsername(), container.getPassword(),
                "Testcontainers postgres:16-alpine");
    }

    private void initialise() {
        try (Connection admin = DriverManager.getConnection(adminUrl, adminUser, adminPassword);
             Statement st = admin.createStatement()) {
            // databaseName is generated above from hex digits only; not external input.
            st.execute("CREATE DATABASE " + databaseName);
        } catch (SQLException e) {
            throw new IllegalStateException("could not create test database", e);
        }
        String bootstrap;
        try {
            bootstrap = Files.readString(Path.of("db", "bootstrap", "01-roles-and-schema.sql"));
        } catch (IOException e) {
            throw new IllegalStateException("bootstrap script not found; run tests from 2-settlement-engine", e);
        }
        try (Connection admin = DriverManager.getConnection(databaseUrl, adminUser, adminPassword);
             Statement st = admin.createStatement()) {
            st.execute(bootstrap);
            // Test-only constants; real passwords come from .env via 02-set-passwords.sh.
            st.execute("ALTER ROLE knotpay_migrator PASSWORD '" + MIGRATOR_PASSWORD + "'");
            st.execute("ALTER ROLE knotpay_app PASSWORD '" + APP_PASSWORD + "'");
        } catch (SQLException e) {
            throw new IllegalStateException("could not bootstrap test database", e);
        }
        Runtime.getRuntime().addShutdownHook(new Thread(this::dropDatabase));
    }

    private void dropDatabase() {
        try (Connection admin = DriverManager.getConnection(adminUrl, adminUser, adminPassword);
             Statement st = admin.createStatement()) {
            st.execute("DROP DATABASE IF EXISTS " + databaseName + " WITH (FORCE)");
        } catch (SQLException e) {
            System.err.println("warning: could not drop test database " + databaseName);
        }
    }

    public String url() {
        return databaseUrl;
    }

    public String source() {
        return source;
    }

    /** Simulates an outage of this database only: refuses new connections and ends the existing ones. */
    public void setConnectionsAllowed(boolean allowed) throws SQLException {
        try (Connection admin = DriverManager.getConnection(adminUrl, adminUser, adminPassword);
             Statement st = admin.createStatement()) {
            st.execute("ALTER DATABASE " + databaseName + " ALLOW_CONNECTIONS " + allowed);
            if (!allowed) {
                st.execute("SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE datname = '" + databaseName + "'");
            }
        }
    }

    public Connection connectAsMigrator() throws SQLException {
        return DriverManager.getConnection(databaseUrl, MIGRATOR_USER, MIGRATOR_PASSWORD);
    }

    public Connection connectAsApp() throws SQLException {
        return DriverManager.getConnection(databaseUrl, APP_USER, APP_PASSWORD);
    }
}
