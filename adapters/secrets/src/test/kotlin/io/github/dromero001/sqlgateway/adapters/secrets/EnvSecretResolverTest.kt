package io.github.dromero001.sqlgateway.adapters.secrets

import io.github.dromero001.sqlgateway.domain.Outcome
import io.github.dromero001.sqlgateway.domain.SecretReference
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test

class EnvSecretResolverTest {
    private val environment = mapOf("SALES_DB_PASSWORD" to "s3cret", "EMPTY" to "")
    private val resolver = EnvSecretResolver(environment::get)

    @Test
    fun `an env reference resolves to the variable's value`() {
        resolver.resolve(SecretReference.Env("SALES_DB_PASSWORD")) shouldBe Outcome.Success("s3cret")
    }

    @Test
    fun `a variable that is not set, or empty, is an error that names the reference`() {
        listOf("MISSING", "EMPTY").forEach { variable ->
            resolver
                .resolve(SecretReference.Env(variable))
                .shouldBeInstanceOf<Outcome.Failure>()
                .error
                .message shouldContain "env:$variable"
        }
    }

    @Test
    fun `keychain references are refused with a pointer to env, since v1 does not read keychains`() {
        val message =
            resolver
                .resolve(SecretReference.Keychain("sales-db"))
                .shouldBeInstanceOf<Outcome.Failure>()
                .error
                .message
        message shouldContain "keychain:sales-db"
        message shouldContain "env:"
    }

    @Test
    fun `an error never contains a secret value`() {
        val message = (resolver.resolve(SecretReference.Env("EMPTY")) as Outcome.Failure).error.message
        environment.values.filter { it.isNotEmpty() }.forEach { message shouldNotContain it }
    }
}
