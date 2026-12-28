package io.github.dromero001.sqlgateway.adapters.jdbc

import io.github.dromero001.sqlgateway.adapters.sqlparser.JSqlParserClassifier
import io.github.dromero001.sqlgateway.application.port.QueryRequest
import io.github.dromero001.sqlgateway.domain.ConnectionName
import io.github.dromero001.sqlgateway.domain.Engine
import io.github.dromero001.sqlgateway.domain.Limits
import io.github.dromero001.sqlgateway.domain.Masker
import io.github.dromero001.sqlgateway.domain.Outcome
import io.github.dromero001.sqlgateway.domain.QueryPolicy
import io.github.dromero001.sqlgateway.domain.ResultTableBuilder
import io.github.dromero001.sqlgateway.domain.Verdict
import io.github.dromero001.sqlgateway.domain.WriteAccess
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfSystemProperty
import java.nio.file.Files

// Local engines: they run with every build.

class H2ContractTest : JdbcContractTest() {
    override val db = H2TestDatabase()

    @Test
    fun `tables come with the engine's row-count estimate where it keeps one`() {
        val name = (ConnectionName.parse("test") as Outcome.Success).value
        val tables = (db.gateway().tables(name, "public", "customers") as Outcome.Success).value
        tables.single().estimatedRows shouldBe 3L
    }
}

class H2DefenceTest : DefenceTest() {
    override val db = H2TestDatabase()
}

class SqliteContractTest : JdbcContractTest() {
    override val db = SqliteTestDatabase()

    @Test
    fun `a database file the OS user cannot write is reported as read-only`() {
        val copy = Files.createTempDirectory("sql-gateway-ro").resolve("copy.db")
        Files.copy(db.file, copy)
        copy.toFile().setReadOnly()
        val readOnly =
            object : TestDatabase() {
                override val engine = db.engine
                override val url = "jdbc:sqlite:" + copy.toAbsolutePath()
                override val admin = Account(null, null)
                override val reader: Account? = null
                override val schema: String? = null
            }
        val name = (ConnectionName.parse("test") as Outcome.Success).value

        val status = (readOnly.gateway().status(name) as Outcome.Success).value

        status.writeAccess.shouldBeInstanceOf<WriteAccess.ReadOnly>()
    }
}

class SqliteDefenceTest : DefenceTest() {
    override val db = SqliteTestDatabase()
}

// Engines in containers: tagged, and enabled only for the engines named in -Psqlgateway.engines (CI, with Docker).

@Tag("containers")
@EnabledIfSystemProperty(named = "sqlgateway.engines", matches = ".*postgresql.*")
class PostgresContractTest : JdbcContractTest() {
    override val db by lazy { PostgresTestDatabase() }
}

@Tag("containers")
@EnabledIfSystemProperty(named = "sqlgateway.engines", matches = ".*postgresql.*")
class PostgresDefenceTest : DefenceTest() {
    override val db by lazy { PostgresTestDatabase() }
}

@Tag("containers")
@EnabledIfSystemProperty(named = "sqlgateway.engines", matches = ".*mysql.*")
class MysqlContractTest : JdbcContractTest() {
    override val db by lazy { MysqlTestDatabase() }
}

@Tag("containers")
@EnabledIfSystemProperty(named = "sqlgateway.engines", matches = ".*mysql.*")
class MysqlDefenceTest : DefenceTest() {
    override val db by lazy { MysqlTestDatabase() }
}

@Tag("containers")
@EnabledIfSystemProperty(named = "sqlgateway.engines", matches = ".*mariadb.*")
class MariadbContractTest : JdbcContractTest() {
    override val db by lazy { MariadbTestDatabase() }
}

@Tag("containers")
@EnabledIfSystemProperty(named = "sqlgateway.engines", matches = ".*mariadb.*")
class MariadbDefenceTest : DefenceTest() {
    override val db by lazy { MariadbTestDatabase() }
}

@Tag("containers")
@EnabledIfSystemProperty(named = "sqlgateway.engines", matches = ".*sqlserver.*")
class SqlServerContractTest : JdbcContractTest() {
    override val db by lazy { SqlServerTestDatabase() }
}

@Tag("containers")
@EnabledIfSystemProperty(named = "sqlgateway.engines", matches = ".*sqlserver.*")
class SqlServerDefenceTest : DefenceTest() {
    override val db by lazy { SqlServerTestDatabase() }

    /**
     * Why layer 1 weighs so much here: a statement that carries its own COMMIT leaves nothing for the rollback to undo.
     * The first half shows that the danger is real, the second that the classifier stops it.
     */
    @Test
    fun `a write that commits itself escapes the rollback, so the classifier must refuse it`() {
        val sql = "SELECT 1 DELETE FROM accounts COMMIT"
        val before = db.checksum()
        val limits = Limits(timeoutSeconds = 10, maxRows = 10, maxCellChars = 100, maxResponseChars = 10_000)
        val name = (ConnectionName.parse("test") as Outcome.Success).value

        val outcome =
            db.gateway().query(
                name,
                QueryRequest(sql, emptyList(), limits) { columns, _ ->
                    ResultTableBuilder(columns, columns.map { null }, Masker(ByteArray(32)), limits)
                },
            )
        println("SQLSERVER | $sql -> $outcome")
        try {
            db.checksum() shouldNotBe before
        } finally {
            db.reset()
        }

        QueryPolicy
            .judge(JSqlParserClassifier().classify(sql, Engine.SQLSERVER), Engine.SQLSERVER)
            .shouldBeInstanceOf<Verdict.Refused>()
    }
}
