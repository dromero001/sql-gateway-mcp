package io.github.dromero001.sqlgateway.adapters.jdbc

import io.github.dromero001.sqlgateway.domain.ConnectionName
import io.github.dromero001.sqlgateway.domain.GatewayError
import io.github.dromero001.sqlgateway.domain.Outcome
import io.github.dromero001.sqlgateway.domain.SecretReference
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test
import java.nio.file.Files

class JdbcGatewayTest {
    private fun name(text: String) = (ConnectionName.parse(text) as Outcome.Success).value

    private fun gateway(
        url: String,
        password: SecretReference? = null,
    ) = JdbcGateway(listOf(JdbcConnectionSettings(name("db"), url, "ai", password)), MapSecretResolver(emptyMap()))

    @Test
    fun `a connection that is not configured cannot be reached`() {
        gateway("jdbc:h2:mem:x")
            .schemas(name("other"))
            .shouldBeInstanceOf<Outcome.Failure>()
            .error shouldBe GatewayError.UnknownConnection("other", listOf("db"))
    }

    @Test
    fun `a URL no driver accepts says where to put the driver, without the password`() {
        val error =
            gateway("jdbc:nosuchdb://host/db?password=s3cret")
                .schemas(name("db"))
                .shouldBeInstanceOf<Outcome.Failure>()
                .error
        error.message shouldContain "drivers/"
        error.message shouldNotContain "s3cret"
    }

    @Test
    fun `a password reference that cannot be resolved fails before connecting`() {
        gateway("jdbc:h2:mem:x", SecretReference.Env("NOT_SET"))
            .schemas(name("db"))
            .shouldBeInstanceOf<Outcome.Failure>()
            .error
            .message shouldContain "env:NOT_SET"
    }

    @Test
    fun `an embedded H2 database that does not exist is not created`() {
        val missing = Files.createTempDirectory("sql-gateway-missing").resolve("nothing")
        gateway("jdbc:h2:" + missing.toString().replace('\\', '/'))
            .schemas(name("db"))
            .shouldBeInstanceOf<Outcome.Failure>()
        Files.list(missing.parent).use { it.count() } shouldBe 0L
    }

    @Test
    fun `the drivers folder adds the JARs it holds, and a missing folder adds none`() {
        val folder = Files.createTempDirectory("sql-gateway-drivers")
        DriverLocator
            .withFolder(folder.resolve("absent"))
            .driverFor("jdbc:h2:mem:x")
            ?.javaClass
            ?.name shouldBe
            "org.h2.Driver"
        Files.writeString(folder.resolve("notes.txt"), "not a driver")
        DriverLocator
            .withFolder(folder)
            .driverFor("jdbc:sqlite:x.db")
            ?.javaClass
            ?.simpleName shouldBe "JDBC"
    }

    @Test
    fun `a URL cannot undo a property that keeps the connection safe`() {
        listOf(
            "jdbc:postgresql://localhost:1/x?preferQueryMode=simple",
            "jdbc:postgresql://localhost:1/x?ssl=true&readonly=false",
            "jdbc:mysql://localhost:1/x?allowMultiQueries=true",
            "jdbc:mariadb://localhost:1/x?allowLocalInfile=true",
            "jdbc:sqlite:x.db?open_mode=6",
        ).forEach { url ->
            gateway(url)
                .schemas(name("db"))
                .shouldBeInstanceOf<Outcome.Failure>()
                .error.message shouldContain "sets itself"
        }
    }
}
