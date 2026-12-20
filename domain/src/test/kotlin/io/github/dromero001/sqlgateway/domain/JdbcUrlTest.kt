package io.github.dromero001.sqlgateway.domain

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class JdbcUrlTest {
    @Test
    fun `a password inside the URL is removed before the URL is shown anywhere`() {
        JdbcUrl.redacted("jdbc:postgresql://db/sales?user=ai&password=s3cret&ssl=true") shouldBe
            "jdbc:postgresql://db/sales?user=ai&password=***&ssl=true"
        JdbcUrl.redacted("jdbc:sqlserver://db;databaseName=x;Password=s3cret;encrypt=true") shouldBe
            "jdbc:sqlserver://db;databaseName=x;Password=***;encrypt=true"
        JdbcUrl.redacted("jdbc:mysql://ai:s3cret@db/sales") shouldBe "jdbc:mysql://ai:***@db/sales"
    }

    @Test
    fun `a URL without a password is shown as it is`() {
        JdbcUrl.redacted("jdbc:sqlite:demo.db") shouldBe "jdbc:sqlite:demo.db"
    }
}
