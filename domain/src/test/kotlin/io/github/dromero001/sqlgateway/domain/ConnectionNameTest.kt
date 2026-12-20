package io.github.dromero001.sqlgateway.domain

import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test

class ConnectionNameTest {
    @Test
    fun `a name of letters, digits, dashes and underscores is valid`() {
        ConnectionName
            .parse("sales_db-2")
            .shouldBeInstanceOf<Outcome.Success<ConnectionName>>()
            .value.value shouldBe
            "sales_db-2"
    }

    @Test
    fun `a name with spaces, dots or slashes is refused, so it can never be read as a path or a URL`() {
        listOf("", "sales db", "../etc", "a.b", "jdbc:h2:mem:x", "x".repeat(65)).forEach { candidate ->
            ConnectionName.parse(candidate).shouldBeInstanceOf<Outcome.Failure>()
        }
    }
}
