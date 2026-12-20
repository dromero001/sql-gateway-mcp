package io.github.dromero001.sqlgateway.app.cli

import io.github.dromero001.sqlgateway.app.config.Configuration
import io.github.dromero001.sqlgateway.app.config.ConnectionConfig
import io.github.dromero001.sqlgateway.application.ConnectionWarnings
import io.github.dromero001.sqlgateway.application.port.DatabaseCatalog
import io.github.dromero001.sqlgateway.domain.JdbcUrl
import io.github.dromero001.sqlgateway.domain.Mask
import io.github.dromero001.sqlgateway.domain.Outcome
import io.github.dromero001.sqlgateway.domain.WriteAccess
import java.io.PrintStream
import java.nio.file.Files
import kotlin.io.path.extension
import kotlin.io.path.listDirectoryEntries

/**
 * `--check-config`: what each connection can do, before a client ever connects. For every connection it shows the
 * engine and version and the three read-only layers of ADR 2, and warns when the account can write.
 */
internal class CheckConfig(
    private val out: PrintStream,
    private val catalog: DatabaseCatalog,
) {
    fun run(configuration: Configuration): Int {
        out.println("Audit log:      ${configuration.auditFile}")
        out.println("Drivers folder: ${configuration.driversFolder} (${driverJars(configuration)})")
        val results = configuration.connections.map { connection -> report(connection) }
        out.println()
        return when {
            Result.UNREACHABLE in results -> 1
            Result.WARNINGS in results -> 2
            else -> 0.also { out.println("Every connection is reachable and its account is read-only.") }
        }
    }

    private enum class Result { OK, WARNINGS, UNREACHABLE }

    private fun report(connection: ConnectionConfig): Result {
        out.println()
        out.println("${connection.name}: ${connection.engine.displayName} (${JdbcUrl.redacted(connection.url)})")
        val status = catalog.status(connection.name)
        if (status is Outcome.Success) {
            val value = status.value
            out.println("  engine:  ${value.product} ${value.version}")
            out.println(
                "  layer 1: SQL classifier (JSqlParser): one read-only statement, " +
                    "${connection.engine.displayName} deny list",
            )
            out.println("  layer 2: ${value.readOnlyTransaction}")
            out.println("  layer 3: account ${account(value.writeAccess)}")
        }
        val limits = connection.limits
        out.println(
            "  limits:  timeout ${limits.timeoutSeconds} s, ${limits.maxRows} rows, " +
                "${limits.maxCellChars} characters " +
                "per cell, ${limits.maxResponseChars} per response",
        )
        val masking = connection.masking.joinToString { "${it.pattern} -> ${text(it.mask)}" }
        out.println("  masking: ${masking.ifEmpty { "none" }}")
        val warnings = ConnectionWarnings.of(status)
        warnings.forEach { out.println("  WARNING: $it") }
        return when {
            status is Outcome.Failure -> {
                Result.UNREACHABLE.also {
                    out.println(
                        "  The connection could not be checked.",
                    )
                }
            }

            warnings.isNotEmpty() -> {
                Result.WARNINGS
            }

            else -> {
                Result.OK
            }
        }
    }

    private fun account(access: WriteAccess): String =
        when (access) {
            is WriteAccess.ReadOnly -> "is read-only (${access.evidence})"
            is WriteAccess.CanWrite -> "CAN WRITE (${access.reasons.joinToString("; ")})"
            is WriteAccess.Unknown -> "not checked (${access.reason})"
        }

    private fun text(mask: Mask): String =
        when (mask) {
            Mask.Redact -> "redact"
            Mask.Hash -> "hash"
            is Mask.KeepLast -> "keep-last-${mask.count}"
        }

    private fun driverJars(configuration: Configuration): String {
        val folder = configuration.driversFolder
        if (!Files.isDirectory(folder)) return "not present; the bundled drivers are used"
        val jars = folder.listDirectoryEntries().count { it.extension == "jar" }
        return "$jars extra driver JAR(s)"
    }
}
