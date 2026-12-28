package io.github.dromero001.sqlgateway.app.cli

import io.github.dromero001.sqlgateway.app.config.Configuration
import io.github.dromero001.sqlgateway.app.config.ConfigurationResult
import io.github.dromero001.sqlgateway.app.demo.DemoDatabase
import io.github.dromero001.sqlgateway.app.wiring.Wiring
import io.github.dromero001.sqlgateway.application.ConnectionWarnings
import kotlinx.coroutines.runBlocking
import java.io.InputStream
import java.io.OutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import kotlin.concurrent.thread

/**
 * The command line: serve over stdio (the default), `--check-config`, `--self-check`, `--create-demo`, `--version`
 * and `--help`. Standard output belongs to the MCP protocol while serving, so everything else goes to [err] then.
 */
class Cli(
    private val out: PrintStream,
    private val err: PrintStream,
    private val environment: Map<String, String>,
    private val workingFolder: Path = Path.of(""),
    private val stdin: InputStream = System.`in`,
    private val stdout: OutputStream = System.out,
) {
    fun run(args: Array<String>): Int {
        val options = parse(args) ?: return USAGE_ERROR
        return when {
            options.help -> {
                help()
            }

            options.version -> {
                0.also { out.println("$NAME $version") }
            }

            options.selfCheck -> {
                SelfCheck(out, version).run()
            }

            options.createDemo != null -> {
                createDemo(Path.of(options.createDemo))
            }

            else -> {
                withConfiguration(
                    options,
                ) { configuration -> if (options.checkConfig) check(configuration) else serve(configuration) }
            }
        }
    }

    private data class Options(
        val help: Boolean = false,
        val version: Boolean = false,
        val selfCheck: Boolean = false,
        val checkConfig: Boolean = false,
        val config: String? = null,
        val createDemo: String? = null,
    )

    private fun parse(args: Array<String>): Options? {
        var options = Options()
        val queue = ArrayDeque(args.toList())
        while (queue.isNotEmpty()) {
            options =
                when (val arg = queue.removeFirst()) {
                    "--help", "-h" -> options.copy(help = true)
                    "--version" -> options.copy(version = true)
                    "--self-check" -> options.copy(selfCheck = true)
                    "--check-config" -> options.copy(checkConfig = true)
                    "--config" -> options.copy(config = queue.removeFirstOrNull() ?: return missing(arg))
                    "--create-demo" -> options.copy(createDemo = queue.removeFirstOrNull() ?: return missing(arg))
                    else -> return null.also { err.println("$NAME: unknown option $arg (see --help)") }
                }
        }
        return options
    }

    private fun missing(option: String): Options? =
        null.also { err.println("$NAME: $option needs a value (see --help)") }

    private fun withConfiguration(
        options: Options,
        action: (Configuration) -> Int,
    ): Int {
        val file =
            (options.config ?: environment[CONFIG_VARIABLE])?.let(Path::of)
                ?: workingFolder.resolve(DEFAULT_CONFIG)
        return when (val result = Configuration.load(file)) {
            is ConfigurationResult.Invalid -> {
                err.println("$NAME: the configuration $file is not valid:")
                result.errors.forEach { err.println("  - $it") }
                USAGE_ERROR
            }

            is ConfigurationResult.Valid -> {
                action(result.configuration)
            }
        }
    }

    private fun check(configuration: Configuration): Int =
        Wiring.open(configuration, environment::get).use { wiring ->
            CheckConfig(out, wiring.catalog).run(configuration)
        }

    private fun serve(configuration: Configuration): Int =
        Wiring.open(configuration, environment::get).use { wiring ->
            // From here on, standard output carries only JSON-RPC: anything a library prints goes to standard error.
            if (stdout === System.out) System.setOut(err)
            warnInBackground(configuration, wiring)
            runBlocking { wiring.server(version).serve(stdin, stdout) }
            0
        }

    /** The start-up check of ADR 2: connections whose account can write are reported on standard error. */
    private fun warnInBackground(
        configuration: Configuration,
        wiring: Wiring,
    ) {
        thread(isDaemon = true, name = "sql-gateway-startup-check") {
            configuration.connections.forEach { connection ->
                ConnectionWarnings.of(wiring.catalog.status(connection.name)).forEach { warning ->
                    err.println("$NAME: warning: connection '${connection.name}': $warning")
                }
            }
        }
    }

    private fun createDemo(target: Path): Int {
        if (Files.exists(target)) {
            err.println("$NAME: $target already exists; choose another name or delete it first")
            return USAGE_ERROR
        }
        val file = DemoDatabase.create(target)
        out.println("Demo database written to $file")
        return 0
    }

    private fun help(): Int {
        out.println(
            """
            $NAME $version: an MCP server that gives an AI assistant read-only access to SQL databases.

            Usage: $NAME [--config FILE] [--check-config]
                   $NAME --self-check | --create-demo FILE | --version | --help

            With no option it serves MCP over standard input and output, which is how MCP clients start it.

              --config FILE      the configuration file; default: ${'$'}$CONFIG_VARIABLE, else ./$DEFAULT_CONFIG
              --check-config     check the configuration and every connection: engine, version, the three
                                 read-only layers, limits, masking and warnings. Exit status: 0 all reachable
                                 and read-only, 2 reachable with warnings, 1 invalid or unreachable
              --self-check       check this installation on a generated demo database, end to end
              --create-demo FILE write the demo bank database (SQLite) to FILE
              --version          print the version
            """.trimIndent(),
        )
        return 0
    }

    companion object {
        const val NAME = "sql-gateway-mcp"
        const val CONFIG_VARIABLE = "SQL_GATEWAY_CONFIG"
        const val DEFAULT_CONFIG = "sql-gateway.toml"
        const val USAGE_ERROR = 1

        val version: String by lazy {
            Properties()
                .apply { Cli::class.java.getResourceAsStream("/sql-gateway.properties")?.use(::load) }
                .getProperty("version", "development")
        }
    }
}
