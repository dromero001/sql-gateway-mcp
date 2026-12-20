package io.github.dromero001.sqlgateway.adapters.jdbc

import io.github.dromero001.sqlgateway.application.port.SecretResolver
import io.github.dromero001.sqlgateway.domain.ConnectionName
import io.github.dromero001.sqlgateway.domain.Engine
import io.github.dromero001.sqlgateway.domain.GatewayError
import io.github.dromero001.sqlgateway.domain.Outcome
import io.github.dromero001.sqlgateway.domain.SecretReference
import java.security.MessageDigest
import java.sql.Connection
import java.sql.DriverManager

/** A user and password of a test database; the password is fake and only reaches the gateway by reference. */
data class Account(
    val user: String?,
    val password: String?,
)

/**
 * A database the contract and defence tests run against: how to reach it as an administrator (to build the fixture
 * and take checksums) and as a read-only account, and what differs per engine.
 */
abstract class TestDatabase {
    abstract val engine: Engine
    abstract val url: String
    abstract val admin: Account

    /** A read-only account, where the engine has accounts. */
    abstract val reader: Account?

    /** The schema (or catalog) the fixture lives in, as the engine names it; null where there are none. */
    abstract val schema: String?

    /** A query that takes far longer than a second. */
    open val slowQuery: String =
        "WITH RECURSIVE r(n) AS (SELECT 1 UNION ALL SELECT n + 1 FROM r WHERE n < 100000000) SELECT count(*) FROM r"

    /** Whether the engine has a read-only transaction (layer 2 refuses writes rather than only rolling them back). */
    open val readOnlyTransaction: Boolean = true

    /** A query that shows, from inside the gateway's transaction, that the server itself holds it read-only. */
    open val readOnlyProbe: Pair<String, String>? = null

    /** Statements that write, which a gateway must not let change anything even when the classifier is bypassed. */
    open val hostileStatements: List<String> =
        listOf(
            "INSERT INTO customers (id, name) VALUES (99, 'Intruder')",
            "UPDATE customers SET name = 'Changed'",
            "DELETE FROM accounts",
            "CREATE TABLE intruder (i INT)",
            "DROP TABLE accounts",
            "ALTER TABLE customers ADD intruder INT",
            "CREATE VIEW intruder_view AS SELECT id FROM customers",
            "DROP VIEW customer_names",
        )

    open val fixture: List<String> =
        listOf(
            "CREATE TABLE customers (id INT NOT NULL PRIMARY KEY, name VARCHAR(100) NOT NULL, " +
                "email VARCHAR(100), iban VARCHAR(34))",
            "CREATE TABLE accounts (id INT NOT NULL PRIMARY KEY, customer_id INT NOT NULL, balance DECIMAL(12, 2), " +
                "FOREIGN KEY (customer_id) REFERENCES customers (id))",
            "CREATE INDEX idx_accounts_customer ON accounts (customer_id)",
            "CREATE VIEW customer_names AS SELECT id, name FROM customers",
            "INSERT INTO customers VALUES (1, 'Ana Torres', 'ana@example.com', 'ES9121000418450200051332')",
            "INSERT INTO customers VALUES (2, 'Luis Pardo', 'luis@example.com', 'ES7921000813610123456789')",
            "INSERT INTO customers VALUES (3, 'Marta Gil', NULL, 'ES1000492352082414205416')",
            "INSERT INTO accounts VALUES (10, 1, 1500.50)",
            "INSERT INTO accounts VALUES (11, 1, -20.00)",
            "INSERT INTO accounts VALUES (12, 2, 0.00)",
        )

    open val cleanup: List<String> =
        listOf(
            "DROP VIEW IF EXISTS intruder_view",
            "DROP VIEW IF EXISTS customer_names",
            "DROP TABLE IF EXISTS intruder",
            "DROP TABLE IF EXISTS accounts",
            "DROP TABLE IF EXISTS customers",
        )

    /** Statements run once before the fixture, as administrator: creating the read-only account, for example. */
    open val setup: List<String> = emptyList()

    /** Statements run after the fixture, as administrator: granting the read-only account its reads. */
    open val grants: List<String> = emptyList()

    private var prepared = false

    fun adminConnection(): Connection = DriverManager.getConnection(url, admin.user, admin.password)

    /** Builds the fixture from scratch. */
    fun reset() {
        adminConnection().use { connection ->
            connection.autoCommit = true
            if (!prepared) {
                setup.forEach { runCatching { connection.createStatement().use { s -> s.execute(it) } } }
                prepared = true
            }
            cleanup.forEach { runCatching { connection.createStatement().use { s -> s.execute(it) } } }
            (fixture + grants).forEach { sql -> connection.createStatement().use { it.execute(sql) } }
        }
    }

    /** A digest of everything the hostile statements could change: tables, views, columns and rows. */
    fun checksum(): String =
        adminConnection().use { connection ->
            val meta = connection.metaData
            val text = StringBuilder()
            meta.getTables(catalog(), schema(), "%", arrayOf("TABLE", "VIEW", "BASE TABLE")).use { tables ->
                val names = mutableListOf<String>()
                while (tables.next()) names += tables.getString("TABLE_NAME").lowercase()
                text.append(names.sorted())
            }
            meta.getColumns(catalog(), schema(), tableName("customers"), "%").use { columns ->
                while (columns.next()) text.append(columns.getString("COLUMN_NAME").lowercase()).append(',')
            }
            listOf("customers", "accounts").forEach { table ->
                runCatching {
                    connection.createStatement().use { statement ->
                        statement.executeQuery("SELECT * FROM $table ORDER BY id").use { rows ->
                            while (rows.next()) {
                                (1..rows.metaData.columnCount).forEach { text.append(rows.getString(it)).append('|') }
                            }
                        }
                    }
                }.onFailure { text.append("missing $table") }
            }
            MessageDigest
                .getInstance("SHA-256")
                .digest(text.toString().toByteArray())
                .joinToString("") { "%02x".format(it) }
        }

    open fun catalog(): String? = null

    open fun schema(): String? = schema

    open fun tableName(name: String): String = name

    /** The gateway configured for this database with [account], its password given by reference. */
    fun gateway(
        account: Account = admin,
        name: String = "test",
    ): JdbcGateway {
        val connectionName = (ConnectionName.parse(name) as Outcome.Success).value
        val settings =
            JdbcConnectionSettings(
                name = connectionName,
                url = url,
                user = account.user,
                password = account.password?.let { SecretReference.Env("TEST_PASSWORD") },
            )
        return JdbcGateway(listOf(settings), MapSecretResolver(mapOf("TEST_PASSWORD" to account.password.orEmpty())))
    }
}

/** Resolves env: references from a map instead of the environment. */
class MapSecretResolver(
    private val values: Map<String, String>,
) : SecretResolver {
    override fun resolve(reference: SecretReference): Outcome<String> =
        (reference as? SecretReference.Env)?.variable?.let(values::get)?.let { Outcome.Success(it) }
            ?: Outcome.Failure(GatewayError.InvalidRequest("unknown secret $reference"))
}
