package io.github.dromero001.sqlgateway.domain

/** JDBC URLs as they may be shown: in `list_connections`, `--check-config`, errors and the audit log (ADR 5). */
object JdbcUrl {
    private val passwordParameter = Regex("""(?i)([a-z_]*(?:password|pwd|secret|token))=([^&;]*)""")

    // Up to the last @, since a password may hold one: hiding too much is the safe side.
    private val userInfo = Regex("""^(jdbc:[a-z0-9:]+//[^:/@?;]+):(.+)@""", RegexOption.IGNORE_CASE)
    private val oracleLogin = Regex("""^(jdbc:oracle:[a-z0-9]+:[^/@]+)/(.+)@""", RegexOption.IGNORE_CASE)

    fun redacted(url: String): String =
        url
            .replace(passwordParameter) { "${it.groupValues[1]}=***" }
            .replace(oracleLogin) { "${it.groupValues[1]}/***@" }
            .replace(userInfo) { "${it.groupValues[1]}:***@" }
}
