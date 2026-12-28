package io.github.dromero001.sqlgateway.app.config

import io.github.dromero001.sqlgateway.domain.ColumnPattern
import io.github.dromero001.sqlgateway.domain.ConnectionName
import io.github.dromero001.sqlgateway.domain.Engine
import io.github.dromero001.sqlgateway.domain.JdbcUrl
import io.github.dromero001.sqlgateway.domain.LimitOverrides
import io.github.dromero001.sqlgateway.domain.Limits
import io.github.dromero001.sqlgateway.domain.Mask
import io.github.dromero001.sqlgateway.domain.MaskingRule
import io.github.dromero001.sqlgateway.domain.Outcome
import io.github.dromero001.sqlgateway.domain.SecretReference
import org.tomlj.Toml
import org.tomlj.TomlTable
import java.nio.file.Files
import java.nio.file.Path

/** One configured connection: where it is, who connects, the reference to the password, limits and masking. */
data class ConnectionConfig(
    val name: ConnectionName,
    val url: String,
    val user: String?,
    val password: SecretReference?,
    val limits: Limits,
    val masking: List<MaskingRule>,
    val properties: Map<String, String>,
) {
    val engine: Engine get() = Engine.fromJdbcUrl(url)
}

/** The whole configuration file (`sql-gateway.toml`), checked. */
data class Configuration(
    val connections: List<ConnectionConfig>,
    val auditFile: Path,
    val driversFolder: Path,
) {
    companion object {
        fun load(file: Path): ConfigurationResult =
            if (!Files.isRegularFile(file)) {
                ConfigurationResult.Invalid(listOf("$file: configuration file not found"))
            } else {
                Reader(file).read()
            }
    }
}

sealed interface ConfigurationResult {
    data class Valid(
        val configuration: Configuration,
    ) : ConfigurationResult

    /** Every problem found, each prefixed with the key it is about, so all of them can be fixed in one go. */
    data class Invalid(
        val errors: List<String>,
    ) : ConfigurationResult
}

/** Reads the TOML, collecting every error instead of stopping at the first. */
private class Reader(
    private val file: Path,
) {
    private val errors = mutableListOf<String>()
    private val folder: Path = file.toAbsolutePath().parent

    fun read(): ConfigurationResult {
        val toml = Toml.parse(file)
        if (toml.hasErrors()) {
            return ConfigurationResult.Invalid(
                toml.errors().map { "line ${it.position()?.line() ?: "?"}: ${it.message}" },
            )
        }
        unknownKeys(toml, "", setOf("defaults", "audit", "drivers", "connections"))
        val defaultsTable = table(toml, "defaults", "defaults")
        val defaults = defaultsTable?.let { defaults(it) } ?: Limits.DEFAULTS
        val auditFile = section(toml, "audit", "file", "sql-gateway-audit.jsonl")
        val driversFolder = section(toml, "drivers", "folder", "drivers")
        val table = table(toml, "connections", "connections")
        val connections =
            table
                ?.keySet()
                ?.sorted()
                ?.mapNotNull { name ->
                    runCatching { table.getTable(listOf(name)) }.getOrNull()?.let { connection(name, it, defaults) }
                        ?: null.also { errors += "connections.$name: must be a table" }
                }.orEmpty()
        if (table == null || table.isEmpty) errors += "no connections: add a [connections.<name>] table with a url"
        return if (errors.isEmpty()) {
            ConfigurationResult.Valid(Configuration(connections, auditFile, driversFolder))
        } else {
            ConfigurationResult.Invalid(errors.toList())
        }
    }

    /** The table under [key], or null: when it is absent, and when it is something else, which is an error. */
    private fun table(
        parent: TomlTable,
        key: String,
        where: String,
    ): TomlTable? {
        if (!parent.contains(key)) return null
        return runCatching { parent.getTable(key) }.getOrNull() ?: null.also { errors += "$where: must be a table" }
    }

    private fun section(
        toml: TomlTable,
        name: String,
        key: String,
        default: String,
    ): Path {
        val table = table(toml, name, name) ?: return folder.resolve(default)
        unknownKeys(table, "$name.", setOf(key))
        return folder.resolve(string(table, key, "$name.$key") ?: default)
    }

    private fun defaults(table: TomlTable): Limits {
        unknownKeys(table, "defaults.", limitKeys)
        val overrides = overrides(table, "defaults.")
        val limits = overrides.over(Limits.DEFAULTS)
        return checkedLimits(limits, "defaults.") ?: Limits.DEFAULTS
    }

    private fun connection(
        name: String,
        table: TomlTable,
        defaults: Limits,
    ): ConnectionConfig? {
        val key = "connections.$name"
        unknownKeys(table, "$key.", limitKeys + setOf("url", "user", "password", "properties", "mask"))
        val parsedName = parsed(name, key, ConnectionName::parse)
        val url = string(table, "url", "$key.url")
        if (url == null && !table.contains("url")) errors += "$key.url: required"
        if (url != null && JdbcUrl.redacted(url) != url) {
            errors += "$key.url: the URL holds a password; give it as password = \"env:VARIABLE\" instead"
        }
        val password =
            string(
                table,
                "password",
                "$key.password",
            )?.let { parsed(it, "$key.password", SecretReference::parse) }
        val limits = checkedLimits(overrides(table, "$key.").over(defaults), "$key.")
        val masking = masking(table, key)
        val properties = properties(table, key)
        return if (parsedName != null && url != null && limits != null) {
            ConnectionConfig(
                parsedName,
                resolveFile(url),
                string(table, "user", "$key.user"),
                password,
                limits,
                masking,
                properties,
            )
        } else {
            null
        }
    }

    private fun masking(
        table: TomlTable,
        key: String,
    ): List<MaskingRule> {
        if (!table.contains("mask")) return emptyList()
        val array =
            runCatching { table.getArray("mask") }.getOrNull()
                ?: return emptyList<MaskingRule>().also { errors += "$key.mask: must be [[$key.mask]] tables" }
        return (0 until array.size()).mapNotNull { index ->
            val where = "$key.mask[$index]"
            val rule =
                runCatching { array.getTable(index) }.getOrNull()
                    ?: return@mapNotNull null.also { errors += "$where: must be a table" }
            unknownKeys(rule, "$where.", setOf("column", "with"))
            val pattern = parsed(string(rule, "column", "$where.column"), "$where.column", ColumnPattern::parse)
            val mask = parsed(string(rule, "with", "$where.with"), "$where.with", Mask::parse)
            if (pattern != null && mask != null) MaskingRule(pattern, mask) else null
        }
    }

    private fun <T> parsed(
        text: String?,
        key: String,
        parse: (String) -> Outcome<T>,
    ): T? {
        if (text == null) return null.also { errors += "$key: required" }
        return when (val outcome = parse(text)) {
            is Outcome.Success -> {
                outcome.value
            }

            is Outcome.Failure -> {
                null.also {
                    errors +=
                        "$key: ${outcome.error.message.removePrefix("Invalid request: ")}"
                }
            }
        }
    }

    private fun properties(
        table: TomlTable,
        key: String,
    ): Map<String, String> {
        val properties = table(table, "properties", "$key.properties") ?: return emptyMap()
        return properties
            .keySet()
            .associateWith { name ->
                properties.get(listOf(name))?.toString().orEmpty()
            }.also {
                if (it.keys.any { name -> name.equals("password", ignoreCase = true) }) {
                    errors +=
                        "$key.properties: a password goes in password = \"env:VARIABLE\""
                }
            }
    }

    private fun overrides(
        table: TomlTable,
        prefix: String,
    ) = LimitOverrides(
        timeoutSeconds = int(table, "timeout_seconds", prefix),
        maxRows = int(table, "max_rows", prefix),
        maxCellChars = int(table, "max_cell_chars", prefix),
        maxResponseChars = int(table, "max_response_chars", prefix),
    )

    private fun checkedLimits(
        limits: Limits,
        prefix: String,
    ): Limits? =
        when (
            val checked =
                Limits.of(
                    limits.timeoutSeconds,
                    limits.maxRows,
                    limits.maxCellChars,
                    limits.maxResponseChars,
                )
        ) {
            is Outcome.Success -> {
                checked.value
            }

            is Outcome.Failure -> {
                val message = checked.error.message.removePrefix("Invalid request: ")
                errors += "$prefix${message.substringBefore(' ')}: $message"
                null
            }
        }

    private fun int(
        table: TomlTable,
        key: String,
        prefix: String,
    ): Int? {
        if (!table.contains(key)) return null
        val value = runCatching { table.getLong(key) }.getOrNull()
        return when {
            value == null -> null.also { errors += "$prefix$key: must be a whole number" }
            value !in Int.MIN_VALUE..Int.MAX_VALUE -> null.also { errors += "$prefix$key: too large" }
            else -> value.toInt()
        }
    }

    private fun string(
        table: TomlTable,
        key: String,
        where: String,
    ): String? {
        if (!table.contains(key)) return null
        return runCatching { table.getString(key) }.getOrNull() ?: null.also { errors += "$where: must be a string" }
    }

    private fun unknownKeys(
        table: TomlTable,
        prefix: String,
        known: Set<String>,
    ) {
        if (prefix == "connections.") return
        table
            .keySet()
            .filter { it !in known }
            .sorted()
            .forEach { errors += "$prefix$it: unknown key" }
    }

    /** A relative SQLite path is taken from the configuration's folder, not from the folder the client started in. */
    private fun resolveFile(url: String): String {
        val prefix = "jdbc:sqlite:"
        val path = url.removePrefix(prefix)
        val plainFile = url.startsWith(prefix) && !path.startsWith(":") && !path.startsWith("file:") && '?' !in path
        return if (plainFile && !Path.of(path).isAbsolute) prefix + folder.resolve(path).toAbsolutePath() else url
    }

    private companion object {
        val limitKeys = setOf("timeout_seconds", "max_rows", "max_cell_chars", "max_response_chars")
    }
}
