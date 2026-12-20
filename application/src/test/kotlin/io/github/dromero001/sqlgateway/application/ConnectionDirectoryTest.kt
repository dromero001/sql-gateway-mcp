package io.github.dromero001.sqlgateway.application

import io.github.dromero001.sqlgateway.domain.GatewayError
import io.github.dromero001.sqlgateway.domain.Outcome
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test

class ConnectionDirectoryTest {
    private val fixture = Fixture()

    @Test
    fun `a configured connection is found by its name`() {
        fixture.directory.find("sales") shouldBe Outcome.Success(fixture.profile)
    }

    @Test
    fun `an unknown name fails with the names that do exist, so the model can pick one`() {
        fixture.directory
            .find("hr")
            .shouldBeInstanceOf<Outcome.Failure>()
            .error shouldBe
            GatewayError.UnknownConnection("hr", listOf("sales"))
    }

    @Test
    fun `a name that cannot be a connection name fails as an invalid request`() {
        fixture.directory
            .find("jdbc:postgresql://evil/db")
            .shouldBeInstanceOf<Outcome.Failure>()
            .error
            .shouldBeInstanceOf<GatewayError.InvalidRequest>()
    }

    @Test
    fun `two connections cannot share a name`() {
        val duplicated = runCatching { ConnectionDirectory(listOf(fixture.profile, fixture.profile)) }
        duplicated.isFailure shouldBe true
    }
}
