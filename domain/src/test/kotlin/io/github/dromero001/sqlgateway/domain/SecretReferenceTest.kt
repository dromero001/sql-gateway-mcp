package io.github.dromero001.sqlgateway.domain

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test

class SecretReferenceTest {
    @Test
    fun `a secret is referred to by an environment variable or a keychain entry`() {
        SecretReference.parse("env:SALES_DB_PASSWORD") shouldBe
            Outcome.Success(SecretReference.Env("SALES_DB_PASSWORD"))
        SecretReference.parse("keychain:sales-db") shouldBe Outcome.Success(SecretReference.Keychain("sales-db"))
    }

    @Test
    fun `anything else is refused without repeating it, because it may be the password itself`() {
        val error = SecretReference.parse("hunter2").shouldBeInstanceOf<Outcome.Failure>().error
        error.message shouldNotContain "hunter2"
        SecretReference.parse("env:").shouldBeInstanceOf<Outcome.Failure>()
        SecretReference.parse("env:BAD NAME").shouldBeInstanceOf<Outcome.Failure>()
    }

    @Test
    fun `a reference prints as written, never as a value`() {
        SecretReference.Env("X").toString() shouldBe "env:X"
        SecretReference.Keychain("db").toString() shouldBe "keychain:db"
    }
}
