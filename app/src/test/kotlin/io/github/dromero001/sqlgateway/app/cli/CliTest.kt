package io.github.dromero001.sqlgateway.app.cli

import io.github.dromero001.sqlgateway.app.demo.DemoDatabase
import io.kotest.matchers.longs.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path

class CliTest {
    private val folder = Files.createTempDirectory("sql-gateway-cli")
    private val out = ByteArrayOutputStream()
    private val err = ByteArrayOutputStream()

    private fun run(
        vararg args: String,
        environment: Map<String, String> = emptyMap(),
    ): Int =
        Cli(PrintStream(out, true), PrintStream(err, true), environment, workingFolder = folder).run(arrayOf(*args))

    private fun output() = out.toString()

    private fun errors() = err.toString()

    private fun config(body: String): Path =
        folder.resolve("sql-gateway.toml").also {
            Files.writeString(it, body.trimIndent())
        }

    private fun demoConfig(file: Path = DemoDatabase.create(folder.resolve("bank.db"))): Path =
        config(
            """
            [connections.demo]
            url = "jdbc:sqlite:${file.toAbsolutePath().toString().replace('\\', '/')}"

            [[connections.demo.mask]]
            column = "*.iban"
            with = "keep-last-4"
            """,
        )

    @Test
    fun `--help explains the options and the configuration file`() {
        run("--help") shouldBe 0
        output() shouldContain "--check-config"
        output() shouldContain "--self-check"
        output() shouldContain "sql-gateway.toml"
    }

    @Test
    fun `--version prints the version`() {
        run("--version") shouldBe 0
        output() shouldContain "sql-gateway-mcp "
    }

    @Test
    fun `an unknown option is an error`() {
        run("--frobnicate") shouldBe 1
        errors() shouldContain "--frobnicate"
    }

    @Test
    fun `an invalid configuration is reported on standard error with every problem`() {
        config(
            """
            [connections.sales]
            password = "hunter2"
            """,
        )

        run("--check-config") shouldBe 1
        errors() shouldContain "connections.sales.url: required"
        errors() shouldContain "connections.sales.password"
        errors() shouldNotContain "hunter2"
    }

    @Test
    fun `the configuration is found through SQL_GATEWAY_CONFIG, or --config`() {
        val file = demoConfig()
        val elsewhere = Files.createTempDirectory("sql-gateway-elsewhere").resolve("other.toml")
        Files.copy(file, elsewhere)
        Files.delete(file)

        run("--check-config", environment = mapOf("SQL_GATEWAY_CONFIG" to elsewhere.toString())) shouldBe 2
        run("--check-config", "--config", elsewhere.toString()) shouldBe 2
        run("--check-config") shouldBe 1
    }

    @Test
    fun `--check-config shows, per connection, the engine, the three read-only layers and the warnings`() {
        demoConfig()

        val status = run("--check-config")

        output() shouldContain "demo"
        output() shouldContain "SQLite"
        output() shouldContain "layer 1"
        output() shouldContain "layer 2"
        output() shouldContain "layer 3"
        output() shouldContain "masking: *.iban -> keep-last-4"
        output() shouldContain "WARNING"
        status shouldBe 2
    }

    @Test
    fun `--check-config exits with 0 when every connection is reachable and read-only`() {
        val file = DemoDatabase.create(folder.resolve("bank.db"))
        file.toFile().setReadOnly()
        demoConfig(file)

        run("--check-config") shouldBe 0
        output() shouldNotContain "WARNING"
    }

    @Test
    fun `--check-config exits with 1 when a connection cannot be reached`() {
        config(
            """
            [connections.missing]
            url = "jdbc:sqlite:${folder.resolve("nothing-here.db").toString().replace('\\', '/')}"
            """,
        )

        run("--check-config") shouldBe 1
        output() shouldContain "could not"
    }

    @Test
    fun `--self-check runs the whole stack on a demo database and says it passed`() {
        run("--self-check") shouldBe 0
        output() shouldContain "self-check passed"
    }

    @Test
    fun `--create-demo writes the demo database where it is told`() {
        val target = folder.resolve("out").resolve("bank-demo.db")

        run("--create-demo", target.toString()) shouldBe 0

        Files.size(target) shouldBeGreaterThan 0L
        output() shouldContain target.toString()
    }

    @Test
    fun `--create-demo never overwrites a file`() {
        val target = Files.writeString(folder.resolve("mine.db"), "precious")

        run("--create-demo", target.toString()) shouldBe 1

        Files.readString(target) shouldBe "precious"
    }
}
