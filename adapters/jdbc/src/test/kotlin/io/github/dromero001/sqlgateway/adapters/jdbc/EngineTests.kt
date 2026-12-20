package io.github.dromero001.sqlgateway.adapters.jdbc

import io.github.dromero001.sqlgateway.domain.ConnectionName
import io.github.dromero001.sqlgateway.domain.Outcome
import io.github.dromero001.sqlgateway.domain.WriteAccess
import io.kotest.matchers.shouldBe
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
}
