package io.github.dromero001.sqlgateway.app.config

import io.github.dromero001.sqlgateway.domain.ColumnPattern
import io.github.dromero001.sqlgateway.domain.Engine
import io.github.dromero001.sqlgateway.domain.LimitOverrides
import io.github.dromero001.sqlgateway.domain.Limits
import io.github.dromero001.sqlgateway.domain.Mask
import io.github.dromero001.sqlgateway.domain.MaskingRule
import io.github.dromero001.sqlgateway.domain.SecretReference
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

class ConfigurationTest {
    private val folder: Path = Files.createTempDirectory("sql-gateway-config")

    private fun load(toml: String): ConfigurationResult {
        val file = folder.resolve("sql-gateway.toml")
        Files.writeString(file, toml.trimIndent())
        return Configuration.load(file)
    }

    private fun valid(toml: String) = load(toml).shouldBeInstanceOf<ConfigurationResult.Valid>().configuration

    private fun errors(toml: String) = load(toml).shouldBeInstanceOf<ConfigurationResult.Invalid>().errors

    @Test
    fun `a connection needs only a URL, everything else has a default`() {
        val configuration =
            valid(
                """
                [connections.sales]
                url = "jdbc:postgresql://db:5432/sales"
                """,
            )

        val sales = configuration.connections.single()
        sales.name.value shouldBe "sales"
        sales.engine shouldBe Engine.POSTGRESQL
        sales.user shouldBe null
        sales.password shouldBe null
        sales.limits shouldBe Limits.DEFAULTS
        sales.masking shouldBe emptyList()
        configuration.auditFile shouldBe folder.resolve("sql-gateway-audit.jsonl")
        configuration.driversFolder shouldBe folder.resolve("drivers")
    }

    @Test
    fun `defaults, per-connection limits, masking rules and driver properties are read`() {
        val drivers = Files.createTempDirectory("sql-gateway-drivers").toAbsolutePath()
        val configuration =
            valid(
                """
                [defaults]
                timeout_seconds = 10
                max_rows = 100

                [audit]
                file = "logs/audit.jsonl"

                [drivers]
                folder = '$drivers'

                [connections.sales]
                url = "jdbc:postgresql://db/sales"
                user = "readonly_ai"
                password = "env:SALES_DB_PASSWORD"
                max_rows = 500
                max_cell_chars = 200
                properties = { sslmode = "require" }

                [[connections.sales.mask]]
                column = "customers.email"
                with = "hash"

                [[connections.sales.mask]]
                column = "*.iban"
                with = "keep-last-4"
                """,
            )

        val sales = configuration.connections.single()
        sales.user shouldBe "readonly_ai"
        sales.password shouldBe SecretReference.Env("SALES_DB_PASSWORD")
        sales.limits shouldBe
            LimitOverrides(
                maxRows = 500,
                maxCellChars = 200,
            ).over(Limits.DEFAULTS.copy(timeoutSeconds = 10, maxRows = 100))
        sales.masking shouldContainExactly
            listOf(
                MaskingRule(ColumnPattern(null, "customers", "email"), Mask.Hash),
                MaskingRule(ColumnPattern(null, "*", "iban"), Mask.KeepLast(4)),
            )
        sales.properties shouldBe mapOf("sslmode" to "require")
        configuration.auditFile shouldBe folder.resolve("logs/audit.jsonl")
        configuration.driversFolder shouldBe drivers
    }

    @Test
    fun `a relative SQLite file is found next to the configuration, not in the client's working folder`() {
        val configuration =
            valid(
                """
                [connections.demo]
                url = "jdbc:sqlite:demo/bank.db"
                """,
            )

        configuration.connections.single().url shouldBe "jdbc:sqlite:" + folder.resolve("demo/bank.db").toAbsolutePath()
    }

    @Test
    fun `a password written as a value is refused, and the error does not repeat it`() {
        val errors =
            errors(
                """
                [connections.sales]
                url = "jdbc:postgresql://db/sales"
                password = "hunter2"
                """,
            )

        errors.single() shouldContain "connections.sales.password"
        errors.single() shouldContain "env:"
        errors.single() shouldNotContain "hunter2"
    }

    @Test
    fun `a password inside the URL is refused too`() {
        errors(
            """
            [connections.sales]
            url = "jdbc:postgresql://db/sales?user=ai&password=hunter2"
            """,
        ).single() shouldNotContain "hunter2"
    }

    @Test
    fun `every mistake is reported at once, each with the key it is about`() {
        val errors =
            errors(
                """
                [defaults]
                max_rows = 0
                max_row = 5

                [connections."bad name"]
                url = "jdbc:h2:mem:x"

                [connections.sales]
                user = "ai"

                [[connections.sales.mask]]
                column = "email"
                with = "blur"
                """,
            )

        errors shouldContain "defaults.max_rows: max_rows must be a positive number, not 0"
        errors shouldContain "defaults.max_row: unknown key"
        errors.any { "bad name" in it } shouldBe true
        errors shouldContain "connections.sales.url: required"
        errors.any { it.startsWith("connections.sales.mask[0].column") } shouldBe true
        errors.any { it.startsWith("connections.sales.mask[0].with") } shouldBe true
    }

    @Test
    fun `a configuration without connections is refused`() {
        errors("").single() shouldContain "no connections"
    }

    @Test
    fun `TOML syntax errors are reported with their line`() {
        errors("[connections.sales\nurl = 1").first() shouldContain "line 1"
    }

    @Test
    fun `a missing file is reported as such`() {
        Configuration
            .load(folder.resolve("absent.toml"))
            .shouldBeInstanceOf<ConfigurationResult.Invalid>()
            .errors
            .single() shouldContain "not found"
    }

    @Test
    fun `the example configurations of the repository are valid`() {
        listOf("sql-gateway.toml", "demo.toml").forEach { example ->
            Configuration
                .load(Path.of("..", "examples", example))
                .shouldBeInstanceOf<ConfigurationResult.Valid>()
        }
    }

    @Test
    fun `a key of the wrong shape is an error with its name, never an exception`() {
        errors("defaults = 3\nconnections = 5") shouldContainAll
            listOf("defaults: must be a table", "connections: must be a table")
        errors("[connections]\nsales = 5") shouldContain "connections.sales: must be a table"
        errors("audit = 1\n[connections.sales]\nurl = 'jdbc:h2:mem:x'") shouldContain "audit: must be a table"
        errors("[connections]\nsales = { url = 'jdbc:h2:mem:x', mask = 3, properties = 4 }").let {
            it.single { error -> error.startsWith("connections.sales.mask") }
            it shouldContain "connections.sales.properties: must be a table"
        }
    }
}
