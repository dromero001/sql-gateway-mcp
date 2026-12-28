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

    @Test
    fun `passwords are hidden in every place a driver takes them`() {
        mapOf(
            "jdbc:oracle:thin:scott/tiger@//db:1521/x" to "jdbc:oracle:thin:scott/***@//db:1521/x",
            "jdbc:mysql://ana:p@ss/word@db/x" to "jdbc:mysql://ana:***@db/x",
            "jdbc:sqlserver://db;user=a;trustStorePassword=b;x=1" to
                "jdbc:sqlserver://db;user=a;trustStorePassword=***;x=1",
            "jdbc:postgresql://db/x?sslpassword=b&accessToken=c" to
                "jdbc:postgresql://db/x?sslpassword=***&accessToken=***",
            "jdbc:postgresql://db:5432/x" to "jdbc:postgresql://db:5432/x",
        ).forEach { (url, shown) -> JdbcUrl.redacted(url) shouldBe shown }
    }
}
