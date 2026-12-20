package io.github.dromero001.sqlgateway.domain

/** The SQL engines the server knows. Any other engine with a JDBC driver works through [GENERIC], untested. */
enum class Engine(
    val displayName: String,
    private val urlPrefix: String?,
) {
    POSTGRESQL("PostgreSQL", "jdbc:postgresql:"),
    MYSQL("MySQL", "jdbc:mysql:"),
    MARIADB("MariaDB", "jdbc:mariadb:"),
    SQLSERVER("SQL Server", "jdbc:sqlserver:"),
    SQLITE("SQLite", "jdbc:sqlite:"),
    H2("H2", "jdbc:h2:"),
    GENERIC("Generic JDBC", null),
    ;

    /** Whether its driver is bundled and the contract and defence tests run against it in CI. */
    val testedInCi: Boolean get() = this != GENERIC

    companion object {
        fun fromJdbcUrl(url: String): Engine =
            entries.firstOrNull { it.urlPrefix != null && url.startsWith(it.urlPrefix, ignoreCase = true) } ?: GENERIC
    }
}
