package io.github.dromero001.sqlgateway.app

import io.github.dromero001.sqlgateway.app.cli.Cli
import kotlin.system.exitProcess

/** Starts the server, or one of the command-line checks: see `--help`. */
fun main(args: Array<String>) {
    // kotlin-logging (used by the MCP SDK) would print a start-up line to standard output, which is the protocol's.
    System.setProperty("kotlin-logging.logStartupMessage", "false")
    exitProcess(Cli(System.out, System.err, System.getenv()).run(args))
}
