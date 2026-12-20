package io.github.dromero001.sqlgateway.domain

import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test

class ColumnPatternTest {
    private fun pattern(text: String) =
        ColumnPattern.parse(text).shouldBeInstanceOf<Outcome.Success<ColumnPattern>>().value

    @Test
    fun `a pattern names a table and a column, either of which may be a wildcard`() {
        pattern("customers.email").matches(schema = "public", table = "customers", column = "email") shouldBe true
        pattern("customers.email").matches(schema = null, table = "accounts", column = "email") shouldBe false
        pattern("*.iban").matches(schema = null, table = "accounts", column = "iban") shouldBe true
        pattern("customers.*").matches(schema = null, table = "customers", column = "name") shouldBe true
    }

    @Test
    fun `matching ignores case, as most engines do for unquoted names`() {
        pattern("Customers.EMAIL").matches(schema = null, table = "CUSTOMERS", column = "email") shouldBe true
    }

    @Test
    fun `a schema may be named too`() {
        pattern("crm.customers.email").matches(schema = "crm", table = "customers", column = "email") shouldBe true
        pattern("crm.customers.email").matches(schema = "sales", table = "customers", column = "email") shouldBe false
    }

    @Test
    fun `a part the driver could not report matches, because masking errs on the safe side`() {
        pattern("crm.customers.email").matches(schema = null, table = null, column = "email") shouldBe true
    }

    @Test
    fun `a pattern needs a table and a column`() {
        listOf("email", "", "a.b.c.d", "customers.", ".email").forEach { text ->
            ColumnPattern.parse(text).shouldBeInstanceOf<Outcome.Failure>()
        }
    }
}
