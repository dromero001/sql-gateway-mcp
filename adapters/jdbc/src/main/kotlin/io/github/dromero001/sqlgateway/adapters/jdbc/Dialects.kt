package io.github.dromero001.sqlgateway.adapters.jdbc

import io.github.dromero001.sqlgateway.domain.Engine
import io.github.dromero001.sqlgateway.domain.ReportedColumn
import io.github.dromero001.sqlgateway.domain.WriteAccess
import org.postgresql.PGResultSetMetaData
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.sql.ResultSetMetaData
import java.sql.SQLException

internal object PostgresDialect : Dialect(Engine.POSTGRESQL) {
    override val readOnlyTransaction =
        "a READ ONLY transaction (SET TRANSACTION READ ONLY), rolled back after every call"

    override fun isSystemSchema(name: String) =
        name.lowercase().let { it == "information_schema" || it.startsWith("pg_") }

    // The extended protocol never runs more than one statement per call.
    override fun properties() = mapOf("readOnly" to "true", "preferQueryMode" to "extended")

    // With stringtype=unspecified a text parameter takes the type of what it is compared with: a date, a uuid…
    override fun defaults() = mapOf("connectTimeout" to "10", "loginTimeout" to "10", "stringtype" to "unspecified")

    override fun sessionStatements(timeoutSeconds: Int) =
        listOf("SET TRANSACTION READ ONLY", "SET LOCAL statement_timeout = ${timeoutSeconds * MILLIS}")

    override fun writeAccess(
        connection: Connection,
        url: String,
    ): WriteAccess {
        val reasons = connection.strings(PRIVILEGED_ROLES).mapTo(mutableListOf()) { it.first().orEmpty() }
        connection.strings(WRITABLE_TABLES).mapTo(reasons) { it.first().orEmpty() }
        connection
            .strings(
                "SELECT 'CREATE on schema ' || nspname FROM pg_namespace " +
                    "WHERE has_schema_privilege(nspname, 'CREATE') AND nspname NOT LIKE 'pg\\_%' " +
                    "AND nspname <> 'information_schema' ORDER BY 1 LIMIT 5",
            ).mapTo(reasons) { it.first().orEmpty() }
        return if (reasons.isEmpty()) {
            WriteAccess.ReadOnly(
                "no superuser, CREATE, INSERT, UPDATE, DELETE or TRUNCATE privilege found, own or by a role",
            )
        } else {
            WriteAccess.CanWrite(reasons)
        }
    }

    /** PostgreSQL reports the alias as the column name; its own metadata knows the base column. */
    override fun source(
        meta: ResultSetMetaData,
        column: Int,
    ): ReportedColumn {
        val pg = meta.unwrap(PGResultSetMetaData::class.java)
        return ReportedColumn(
            label = meta.getColumnLabel(column),
            schema = pg.getBaseSchemaName(column)?.ifBlank { null },
            table = pg.getBaseTableName(column)?.ifBlank { null },
            column = pg.getBaseColumnName(column)?.ifBlank { null },
        )
    }

    override fun estimatedRows(connection: Connection) =
        connection.estimates(
            "SELECT n.nspname, c.relname, c.reltuples FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace " +
                "WHERE c.relkind IN ('r', 'p', 'm')",
        )

    private const val MILLIS = 1_000

    /** Attributes and predefined roles that write or run programs, held by the account or by any role it can take. */
    private const val PRIVILEGED_ROLES =
        """
        SELECT CASE WHEN r.rolname = current_user THEN '' ELSE 'through the role ' || r.rolname || ': ' END ||
               concat_ws(', ', CASE WHEN r.rolsuper THEN 'superuser' END, CASE WHEN r.rolcreaterole THEN 'CREATEROLE' END,
                         CASE WHEN r.rolcreatedb THEN 'CREATEDB' END,
                         CASE WHEN r.rolname IN ('pg_write_all_data', 'pg_write_server_files', 'pg_execute_server_program')
                              THEN 'writes' END)
        FROM pg_roles r
        WHERE pg_has_role(current_user, r.oid, 'MEMBER')
          AND (r.rolsuper OR r.rolcreaterole OR r.rolcreatedb
               OR r.rolname IN ('pg_write_all_data', 'pg_write_server_files', 'pg_execute_server_program'))
        ORDER BY 1 LIMIT 5
        """

    /** Tables that the account, or any role it can take, may write, whole or some columns. */
    private const val WRITABLE_TABLES =
        """
        SELECT n.nspname || '.' || c.relname || ': writable' ||
               CASE WHEN r.rolname = current_user THEN '' ELSE ' through the role ' || r.rolname END
        FROM pg_roles r CROSS JOIN pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
        WHERE pg_has_role(current_user, r.oid, 'MEMBER') AND NOT r.rolsuper
          AND c.relkind IN ('r', 'p', 'v', 'f') AND n.nspname <> 'information_schema' AND n.nspname NOT LIKE 'pg\_%'
          AND (has_any_column_privilege(r.oid, c.oid, 'INSERT, UPDATE')
               OR has_table_privilege(r.oid, c.oid, 'DELETE, TRUNCATE'))
        ORDER BY 1 LIMIT 5
        """
}

/** MySQL and MariaDB: the same read-only transaction, each with its own statement timeout. */
internal class MysqlDialect(
    engine: Engine,
) : Dialect(engine) {
    override val readOnlyTransaction =
        "a READ ONLY transaction (START TRANSACTION READ ONLY), rolled back after every call"
    override val schemasAreCatalogs = true

    override fun quote(identifier: String) = "`" + identifier.replace("`", "``") + "`"

    override fun isSystemSchema(name: String) =
        name.lowercase() in setOf("information_schema", "mysql", "performance_schema", "sys")

    override fun properties() =
        if (engine == Engine.MYSQL) {
            mapOf(
                "allowMultiQueries" to "false",
                "allowLoadLocalInfile" to "false",
                "allowUrlInLocalInfile" to "false",
                "autoDeserialize" to "false",
            )
        } else {
            mapOf("allowMultiQueries" to "false", "allowLocalInfile" to "false")
        }

    // TINYINT(1) is a number that some applications use as a flag: read as a boolean, a 5 would come back as true.
    override fun defaults() = mapOf("connectTimeout" to "10000", "tinyInt1isBit" to "false")

    override fun sessionStatements(timeoutSeconds: Int) =
        listOf(
            if (engine == Engine.MYSQL) {
                "SET SESSION max_execution_time = ${timeoutSeconds * MILLIS}"
            } else {
                "SET SESSION max_statement_time = $timeoutSeconds"
            },
            "START TRANSACTION READ ONLY",
        )

    override fun writeAccess(
        connection: Connection,
        url: String,
    ): WriteAccess {
        val own = connection.strings("SHOW GRANTS").mapNotNull { it.firstOrNull() }
        val roles = own.flatMap(::rolesIn)
        val reasons = own.flatMap(::writesIn).toMutableList()
        try {
            roles.forEach { role ->
                withRole(connection, role).flatMap(::writesIn).filter { it !in reasons }.mapTo(reasons) {
                    "$it, through the role $role"
                }
            }
        } catch (exception: SQLException) {
            if (reasons.isEmpty()) {
                return WriteAccess.Unknown("the grants of its roles could not be read: ${exception.message}")
            }
        }
        return if (reasons.isEmpty()) {
            WriteAccess.ReadOnly("SHOW GRANTS lists no privilege that writes, own or by a role")
        } else {
            WriteAccess.CanWrite(reasons.take(MAX_REASONS))
        }
    }

    /** The account's grants with [role] and the roles inside it; the account itself may ask for these. */
    private fun withRole(
        connection: Connection,
        role: String,
    ): List<String> =
        if (engine == Engine.MYSQL) {
            connection.strings("SHOW GRANTS FOR CURRENT_USER() USING $role").mapNotNull { it.firstOrNull() }
        } else {
            connection.createStatement().use { it.execute("SET ROLE $role") }
            try {
                connection.strings("SHOW GRANTS").mapNotNull { it.firstOrNull() }
            } finally {
                connection.createStatement().use { it.execute("SET ROLE NONE") }
            }
        }

    /** The privileges that write in a `GRANT … ON … TO …`, without the columns of a column grant. */
    private fun writesIn(grant: String): List<String> {
        if (!grant.startsWith("GRANT ") || " ON " !in grant) return emptyList()
        val privileges =
            grant
                .removePrefix("GRANT ")
                .substringBefore(" ON ")
                .replace(columnList, "")
                .split(',')
                .map { it.trim() }
        val on = grant.substringAfter(" ON ").substringBefore(" TO ")
        return privileges.filter(::writes).map { "$it ON $on" }
    }

    /** The roles in a ``GRANT `role`@`%` TO …``, which has no ON: MySQL lists several, MariaDB one per line. */
    private fun rolesIn(grant: String): List<String> =
        if (grant.startsWith("GRANT ") && " ON " !in grant) {
            roleName.findAll(grant.removePrefix("GRANT ").substringBefore(" TO ")).map { it.value }.toList()
        } else {
            emptyList()
        }

    private fun writes(privilege: String): Boolean {
        val name = privilege.uppercase()
        return name in writePrivileges || name.endsWith("_ADMIN")
    }

    override fun estimatedRows(connection: Connection) =
        connection.estimates(
            "SELECT TABLE_SCHEMA, TABLE_NAME, TABLE_ROWS FROM information_schema.TABLES " +
                "WHERE TABLE_TYPE = 'BASE TABLE'",
        )

    private companion object {
        const val MILLIS = 1_000
        const val MAX_REASONS = 5
        val columnList = Regex("""\s*\([^)]*\)""")
        val roleName = Regex("""`[^`]+`(?:@`[^`]*`)?|'[^']+'(?:@'[^']*')?|\w+""")
        val writePrivileges =
            setOf(
                "ALL",
                "ALL PRIVILEGES",
                "INSERT",
                "UPDATE",
                "DELETE",
                "CREATE",
                "DROP",
                "ALTER",
                "INDEX",
                "FILE",
                "SUPER",
                "CREATE ROUTINE",
                "ALTER ROUTINE",
                "EVENT",
                "TRIGGER",
                "CREATE VIEW",
                "CREATE TEMPORARY TABLES",
                "LOCK TABLES",
                "CREATE USER",
                "GRANT OPTION",
                "SHUTDOWN",
                "RELOAD",
            )
    }
}

/** SQL Server has no read-only transaction: the rollback is layer 2, and the read-only account weighs more. */
internal object SqlServerDialect : Dialect(Engine.SQLSERVER) {
    override val readOnlyTransaction =
        "SQL Server has no read-only transaction: every call runs in a transaction that is always rolled back, " +
            "so the read-only account is what stops writes"

    override fun quote(identifier: String) = "[" + identifier.replace("]", "]]") + "]"

    override fun isSystemSchema(name: String) =
        name.lowercase().let { it in setOf("information_schema", "sys", "guest") || it.startsWith("db_") }

    override fun defaults() = mapOf("loginTimeout" to "10")

    override fun explain(sql: String) = sql

    override val explainSession = "SET SHOWPLAN_ALL ON" to "SET SHOWPLAN_ALL OFF"

    override fun writeAccess(
        connection: Connection,
        url: String,
    ): WriteAccess {
        val checks =
            listOf(
                "IS_SRVROLEMEMBER('sysadmin')" to "member of sysadmin",
                "IS_ROLEMEMBER('db_owner')" to "member of db_owner",
                "IS_ROLEMEMBER('db_datawriter')" to "member of db_datawriter",
                "IS_ROLEMEMBER('db_ddladmin')" to "member of db_ddladmin",
                "HAS_PERMS_BY_NAME(DB_NAME(), 'DATABASE', 'INSERT')" to "INSERT on the database",
                "HAS_PERMS_BY_NAME(DB_NAME(), 'DATABASE', 'UPDATE')" to "UPDATE on the database",
                "HAS_PERMS_BY_NAME(DB_NAME(), 'DATABASE', 'DELETE')" to "DELETE on the database",
                "HAS_PERMS_BY_NAME(DB_NAME(), 'DATABASE', 'CREATE TABLE')" to "CREATE TABLE on the database",
            )
        val row = connection.strings("SELECT " + checks.joinToString { it.first }).first()
        val reasons = checks.filterIndexed { index, _ -> row[index] == "1" }.map { it.second }.toMutableList()
        connection.strings(WRITABLE_OBJECTS).mapTo(reasons) { it.first().orEmpty() }
        return if (reasons.isEmpty()) {
            WriteAccess.ReadOnly("no write role or permission found")
        } else {
            WriteAccess.CanWrite(reasons)
        }
    }

    override fun estimatedRows(connection: Connection) =
        connection.estimates(
            "SELECT s.name, t.name, SUM(p.rows) FROM sys.tables t JOIN sys.schemas s ON s.schema_id = t.schema_id " +
                "JOIN sys.partitions p ON p.object_id = t.object_id AND p.index_id IN (0, 1) GROUP BY s.name, t.name",
        )

    /**
     * The effective permissions, whatever role they come from, on every table and view; then the grants on columns
     * alone, which the object's own permissions do not show.
     */
    private const val WRITABLE_OBJECTS =
        """
        SELECT TOP 5 x.reason FROM (
          SELECT p.name + ' on ' + SCHEMA_NAME(o.schema_id) + '.' + o.name AS reason
          FROM sys.objects o CROSS JOIN (VALUES ('INSERT'), ('UPDATE'), ('DELETE'), ('ALTER')) p(name)
          WHERE o.type IN ('U', 'V') AND
                HAS_PERMS_BY_NAME(QUOTENAME(SCHEMA_NAME(o.schema_id)) + '.' + QUOTENAME(o.name), 'OBJECT', p.name) = 1
          UNION ALL
          SELECT 'UPDATE on ' + OBJECT_SCHEMA_NAME(c.object_id) + '.' + OBJECT_NAME(c.object_id) + '.' + c.name
          FROM sys.database_permissions p
          JOIN sys.columns c ON c.object_id = p.major_id AND c.column_id = p.minor_id
          WHERE p.class = 1 AND p.minor_id > 0 AND p.permission_name = 'UPDATE' AND p.state IN ('G', 'W')
            AND (p.grantee_principal_id = DATABASE_PRINCIPAL_ID() OR IS_ROLEMEMBER(USER_NAME(p.grantee_principal_id)) = 1)
        ) x
        """
}

/** SQLite opens the file read-only and refuses writes on the connection; the file's permissions play layer 3. */
internal object SqliteDialect : Dialect(Engine.SQLITE) {
    override val readOnlyTransaction =
        "the file is opened read-only (SQLITE_OPEN_READONLY) with PRAGMA query_only, rolled back after every call"

    override val typesPerValue = true

    // 1 is SQLITE_OPEN_READONLY: without SQLITE_OPEN_CREATE, a mistyped path is an error, not a new empty file.
    override fun properties() = mapOf("open_mode" to "1")

    override fun sessionStatements(timeoutSeconds: Int) = listOf("PRAGMA query_only = 1")

    override fun explain(sql: String) = "EXPLAIN QUERY PLAN $sql"

    override fun writeAccess(
        connection: Connection,
        url: String,
    ): WriteAccess {
        val file =
            url
                .removePrefix("jdbc:sqlite:")
                .removePrefix("file:")
                .substringBefore('?')
                .takeUnless { it.isBlank() || it.startsWith(":memory:") }
                ?.let { runCatching { Path.of(it) }.getOrNull() }
                ?: return WriteAccess.Unknown("not a database file")
        return when {
            !Files.exists(file) -> {
                WriteAccess.Unknown("the database file was not found")
            }

            Files.isWritable(file) -> {
                WriteAccess.CanWrite(
                    listOf("SQLite has no accounts, and the database file is writable by this OS user"),
                )
            }

            else -> {
                WriteAccess.ReadOnly("the database file is read-only for this OS user")
            }
        }
    }
}

/**
 * H2 has no read-only transaction. An embedded database is opened read-only (ACCESS_MODE_DATA=r), which holds when
 * the gateway is the one that opens it; a server or in-memory database relies on the rollback and the account.
 */
internal class H2Dialect(
    url: String,
) : Dialect(Engine.H2) {
    private val embedded =
        url.removePrefix("jdbc:h2:").lowercase().let {
            !it.startsWith("mem:") && !it.startsWith("tcp:") &&
                !it.startsWith("ssl:")
        }

    override val readOnlyTransaction =
        if (embedded) {
            "the embedded database is opened read-only (ACCESS_MODE_DATA=r), and every call is rolled back"
        } else {
            "H2 has no read-only transaction for a server or in-memory database: every call is rolled back, " +
                "so the read-only account is what stops writes"
        }

    override fun url(url: String) = if (embedded) "$url;ACCESS_MODE_DATA=r;IFEXISTS=TRUE" else url

    override fun writeAccess(
        connection: Connection,
        url: String,
    ): WriteAccess {
        val reasons = mutableListOf<String>()
        if (connection
                .strings("SELECT IS_ADMIN FROM INFORMATION_SCHEMA.USERS WHERE USER_NAME = CURRENT_USER")
                .firstOrNull()
                ?.firstOrNull()
                ?.equals("TRUE", ignoreCase = true) == true
        ) {
            reasons += "administrator"
        }
        // INFORMATION_SCHEMA.RIGHTS is empty for a plain user; ROLES holds the roles the user has, nested ones too.
        val roles = connection.strings("SELECT ROLE_NAME FROM INFORMATION_SCHEMA.ROLES").mapNotNull { it.first() }
        val user = connection.strings("SELECT CURRENT_USER").first().first()
        connection
            .strings(
                "SELECT GRANTEE, PRIVILEGE_TYPE, TABLE_SCHEMA || '.' || TABLE_NAME " +
                    "FROM INFORMATION_SCHEMA.TABLE_PRIVILEGES WHERE PRIVILEGE_TYPE <> 'SELECT'",
            ).filter { (grantee) -> grantee == user || grantee in roles }
            .mapTo(reasons) { (grantee, privilege, table) ->
                "$privilege on $table" + if (grantee == user) "" else ", through the role $grantee"
            }
        return if (reasons.isEmpty()) {
            WriteAccess.ReadOnly(
                "not an administrator and no write rights on tables, own or by a role; " +
                    "rights on whole schemas are not visible",
            )
        } else {
            WriteAccess.CanWrite(reasons)
        }
    }

    override fun estimatedRows(connection: Connection) =
        connection.estimates(
            "SELECT TABLE_SCHEMA, TABLE_NAME, ROW_COUNT_ESTIMATE FROM INFORMATION_SCHEMA.TABLES " +
                "WHERE TABLE_TYPE = 'BASE TABLE'",
        )
}

/** Any other engine: JDBC's read-only hint where the driver honours it, the rollback, and the account. */
internal object GenericDialect : Dialect(Engine.GENERIC) {
    override val readOnlyTransaction =
        "the driver's read-only hint (Connection.setReadOnly) and a rollback after every call; the engine is not " +
            "tested, so the read-only account is what stops writes"

    override fun explain(sql: String): String? = null

    override fun writeAccess(
        connection: Connection,
        url: String,
    ) = WriteAccess.Unknown("the server has no privilege check for this engine")
}
