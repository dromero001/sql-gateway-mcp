package io.github.dromero001.sqlgateway.adapters.jdbc

import io.github.dromero001.sqlgateway.domain.BindValue
import io.github.dromero001.sqlgateway.domain.Engine
import org.testcontainers.mariadb.MariaDBContainer
import org.testcontainers.mssqlserver.MSSQLServerContainer
import org.testcontainers.mysql.MySQLContainer
import org.testcontainers.postgresql.PostgreSQLContainer
import java.nio.file.Files
import java.nio.file.Path
import java.sql.DriverManager

/** H2 in a file, as the gateway would open an embedded database. */
class H2TestDatabase : TestDatabase() {
    private val folder: Path = Files.createTempDirectory("sql-gateway-h2")
    override val engine = Engine.H2
    override val url =
        "jdbc:h2:" +
            folder
                .resolve("gateway")
                .toAbsolutePath()
                .toString()
                .replace('\\', '/')
    override val admin = Account("sa", "admin-test-only")
    override val reader = Account("reader", "reader-test-only")
    override val schema = "PUBLIC"
    override val indirectWriters = listOf(Account("role_writer", "reader-test-only"))
    override val setup =
        listOf(
            "CREATE USER IF NOT EXISTS reader PASSWORD 'reader-test-only'",
            "CREATE USER IF NOT EXISTS role_writer PASSWORD 'reader-test-only'",
            "CREATE ROLE IF NOT EXISTS tellers",
            "CREATE ROLE IF NOT EXISTS staff",
            "GRANT tellers TO staff",
            "GRANT staff TO role_writer",
        )
    override val grants =
        listOf(
            "GRANT SELECT ON customers, accounts, customer_names TO reader",
            "GRANT SELECT ON customers TO role_writer",
            "GRANT INSERT ON accounts TO tellers",
        )
    override val hostileStatements =
        super.hostileStatements +
            listOf(
                "TRUNCATE TABLE accounts",
                "MERGE INTO customers KEY (id) VALUES (1, 'Changed', NULL, NULL)",
                "CREATE SEQUENCE intruder_seq",
            )

    override fun tableName(name: String) = name.uppercase()
}

/** SQLite in a file. It has no accounts: the file's permissions play that part. */
class SqliteTestDatabase : TestDatabase() {
    val file: Path = Files.createTempDirectory("sql-gateway-sqlite").resolve("gateway.db")
    override val engine = Engine.SQLITE
    override val url = "jdbc:sqlite:" + file.toAbsolutePath()
    override val admin = Account(null, null)
    override val reader: Account? = null
    override val schema: String? = null
    override val valueProbes = listOf(Triple("SELECT x'00ff'", emptyList<BindValue>(), "0x00ff"))
    override val readOnlyProbe = "SELECT query_only FROM pragma_query_only" to "1"
    override val hostileStatements =
        super.hostileStatements +
            listOf(
                "REPLACE INTO customers (id, name) VALUES (1, 'Changed')",
                "CREATE INDEX intruder_idx ON customers (name)",
            )
}

class PostgresTestDatabase : TestDatabase() {
    private val container = Containers.postgres
    override val engine = Engine.POSTGRESQL
    override val url: String = container.jdbcUrl
    override val admin = Account(container.username, container.password)
    override val reader = Account("reader", "reader-test-only")
    override val schema = "public"
    override val slowQuery = "SELECT pg_sleep(30)"
    override val valueProbes =
        listOf(
            Triple("SELECT CAST('1010' AS bit(4))", emptyList(), "1010"),
            Triple("SELECT true", emptyList(), "true"),
            Triple("SELECT id FROM odd_types WHERE day = ?", listOf(BindValue.Text("2026-12-28")), "1"),
            Triple("SELECT id FROM odd_types WHERE id = ?", listOf(BindValue.Text("1")), "1"),
            Triple("SELECT name FROM customers WHERE name = ?", listOf(BindValue.Text("Marta Gil")), "Marta Gil"),
        )
    override val extras =
        super.extras +
            listOf("CREATE TABLE odd_types (id INT, day DATE)", "INSERT INTO odd_types VALUES (1, '2026-12-28')")
    override val readOnlyProbe = "SELECT current_setting('transaction_read_only')" to "on"
    override val indirectWriters =
        listOf("role_writer", "column_writer", "all_writer", "noinherit_writer").map { Account(it, "reader-test-only") }
    override val setup =
        listOf("reader", "role_writer", "column_writer", "all_writer").map {
            "CREATE ROLE $it LOGIN PASSWORD 'reader-test-only'"
        } +
            listOf(
                "CREATE ROLE noinherit_writer LOGIN NOINHERIT PASSWORD 'reader-test-only'",
                "CREATE ROLE tellers",
                "CREATE ROLE staff",
                "GRANT tellers TO staff",
                "GRANT staff TO role_writer",
                "GRANT staff TO noinherit_writer",
                "GRANT pg_write_all_data TO all_writer",
            )
    override val grants =
        listOf(
            "GRANT SELECT ON customers, accounts, customer_names TO reader",
            "GRANT INSERT ON accounts TO tellers",
            "GRANT UPDATE (name) ON customers TO column_writer",
        )
    override val cleanup = super.cleanup + "DROP SEQUENCE IF EXISTS intruder_seq"
    override val hostileStatements =
        super.hostileStatements +
            listOf(
                "WITH d AS (DELETE FROM accounts RETURNING *) SELECT * FROM d",
                "TRUNCATE accounts",
                "SELECT * INTO intruder FROM customers",
                "CREATE SEQUENCE intruder_seq",
            )
}

/** MySQL and MariaDB name their databases catalogs; the fixture lives in the container's database, "test". */
abstract class MysqlFamilyTestDatabase(
    container: org.testcontainers.containers.JdbcDatabaseContainer<*>,
) : TestDatabase() {
    override val url: String = container.jdbcUrl
    override val admin = Account("root", container.password)
    override val reader = Account("reader", "reader-test-only")
    override val schema = "test"
    override val slowQuery = "SELECT SLEEP(30)"
    override val valueProbes =
        listOf(
            Triple("SELECT stars FROM odd_types", emptyList<BindValue>(), "5"),
            Triple("SELECT bits FROM odd_types", emptyList(), "515"),
            Triple("SELECT flag FROM odd_types", emptyList(), "true"),
        )
    override val extras =
        super.extras +
            listOf(
                "CREATE TABLE odd_types (stars TINYINT(1), bits BIT(10), flag BIT(1))",
                "INSERT INTO odd_types VALUES (5, 515, 1)",
            )
    override val indirectWriters = listOf("role_writer", "column_writer").map { Account(it, "reader-test-only") }
    override val setup =
        listOf(
            "CREATE USER IF NOT EXISTS 'reader'@'%' IDENTIFIED BY 'reader-test-only'",
            "GRANT SELECT ON test.* TO 'reader'@'%'",
            "CREATE USER 'role_writer'@'%' IDENTIFIED BY 'reader-test-only'",
            "CREATE USER 'column_writer'@'%' IDENTIFIED BY 'reader-test-only'",
            "GRANT SELECT ON test.* TO 'role_writer'@'%'",
            "CREATE ROLE tellers",
            "CREATE ROLE staff",
            "GRANT INSERT ON test.* TO tellers",
            "GRANT tellers TO staff",
            "GRANT staff TO 'role_writer'@'%'",
        )
    override val grants = listOf("GRANT INSERT (id, name) ON test.customers TO 'column_writer'@'%'")
    override val hostileStatements =
        super.hostileStatements +
            listOf(
                "TRUNCATE TABLE accounts",
                "CREATE TABLE intruder AS SELECT * FROM customers",
                "REPLACE INTO customers (id, name) VALUES (1, 'Changed')",
            )

    override fun catalog() = "test"

    override fun schema(): String? = null
}

class MysqlTestDatabase : MysqlFamilyTestDatabase(Containers.mysql) {
    override val engine = Engine.MYSQL

    // MySQL's max_execution_time interrupts SLEEP() quietly (it returns 1), so the slow query is real work.
    override val slowQuery =
        "SELECT count(*) FROM information_schema.COLLATIONS a, information_schema.COLLATIONS b, " +
            "information_schema.COLLATIONS c, information_schema.COLLATIONS d"

    // Connector/J refuses writes on a read-only connection before they reach the server; this shows the server's
    // own transaction is read-only too.
    override val readOnlyProbe = "SELECT @@transaction_read_only" to "1"
}

class MariadbTestDatabase : MysqlFamilyTestDatabase(Containers.mariadb) {
    override val engine = Engine.MARIADB
    override val readOnlyProbe = "SELECT @@tx_read_only" to "1"
}

/** SQL Server has no read-only transaction: there, layer 2 is the rollback, and layer 3 carries more weight. */
class SqlServerTestDatabase : TestDatabase() {
    private val container = Containers.sqlServer
    override val engine = Engine.SQLSERVER
    override val url: String = container.jdbcUrl + ";databaseName=gateway"
    override val admin = Account(container.username, container.password)
    override val reader = Account("reader", "Gateway_Test_0nly!")
    override val schema = "dbo"
    override val readOnlyTransaction = false
    override val slowQuery =
        "WITH r(n) AS (SELECT 1 UNION ALL SELECT n + 1 FROM r WHERE n < 100000000) " +
            "SELECT count(*) FROM r OPTION (MAXRECURSION 0)"
    override val setup =
        listOf(
            "CREATE LOGIN reader WITH PASSWORD = 'Gateway_Test_0nly!'",
            "CREATE USER reader FOR LOGIN reader",
            "ALTER ROLE db_datareader ADD MEMBER reader",
            "CREATE LOGIN role_writer WITH PASSWORD = 'Gateway_Test_0nly!'",
            "CREATE USER role_writer FOR LOGIN role_writer",
            "CREATE LOGIN column_writer WITH PASSWORD = 'Gateway_Test_0nly!'",
            "CREATE USER column_writer FOR LOGIN column_writer",
            "CREATE ROLE tellers",
            "CREATE ROLE staff",
            "ALTER ROLE tellers ADD MEMBER staff",
            "ALTER ROLE staff ADD MEMBER role_writer",
        )
    override val indirectWriters = listOf("role_writer", "column_writer").map { Account(it, "Gateway_Test_0nly!") }
    override val grants =
        listOf("GRANT INSERT ON accounts TO tellers", "GRANT UPDATE ON customers (name) TO column_writer")
    override val hostileStatements =
        super.hostileStatements +
            listOf(
                "TRUNCATE TABLE accounts",
                "SELECT * INTO intruder FROM customers",
            )
}

/** One container per engine for the whole test run, started on first use (only in CI, where Docker exists). */
object Containers {
    val postgres: PostgreSQLContainer by lazy { PostgreSQLContainer("postgres:17-alpine").apply { start() } }
    val mysql: MySQLContainer by lazy { MySQLContainer("mysql:8.4").apply { start() } }
    val mariadb: MariaDBContainer by lazy { MariaDBContainer("mariadb:11.4").apply { start() } }
    val sqlServer: MSSQLServerContainer by lazy {
        MSSQLServerContainer("mcr.microsoft.com/mssql/server:2022-latest").acceptLicense().apply {
            start()
            DriverManager.getConnection(jdbcUrl, username, password).use { connection ->
                connection.createStatement().use { it.execute("CREATE DATABASE gateway") }
            }
        }
    }
}
