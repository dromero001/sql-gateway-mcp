package io.github.dromero001.sqlgateway.domain

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class EngineTest {
    @Test
    fun `the engine is recognised from the JDBC URL`() {
        Engine.fromJdbcUrl("jdbc:postgresql://db:5432/sales") shouldBe Engine.POSTGRESQL
        Engine.fromJdbcUrl("jdbc:mysql://db/sales") shouldBe Engine.MYSQL
        Engine.fromJdbcUrl("jdbc:mariadb://db/sales") shouldBe Engine.MARIADB
        Engine.fromJdbcUrl("jdbc:sqlserver://db;databaseName=sales") shouldBe Engine.SQLSERVER
        Engine.fromJdbcUrl("jdbc:sqlite:demo.db") shouldBe Engine.SQLITE
        Engine.fromJdbcUrl("jdbc:h2:mem:test") shouldBe Engine.H2
        Engine.fromJdbcUrl("JDBC:PostgreSQL://db/x") shouldBe Engine.POSTGRESQL
    }

    @Test
    fun `any other JDBC URL uses the generic engine`() {
        Engine.fromJdbcUrl("jdbc:oracle:thin:@db:1521/x") shouldBe Engine.GENERIC
    }

    @Test
    fun `only the engines with a bundled driver are tested in CI`() {
        Engine.entries.filter { it.testedInCi } shouldBe Engine.entries - Engine.GENERIC
    }
}
