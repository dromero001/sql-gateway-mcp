package io.github.dromero001.sqlgateway.domain

/** Whether a statement may run, and why not. */
sealed interface Verdict {
    data class Allowed(
        val facts: StatementFacts,
    ) : Verdict

    data class Refused(
        val reason: String,
    ) : Verdict
}

/**
 * The first read-only layer (ADR 2): exactly one statement, a query, with no data-modifying CTE, no INTO, no locking
 * clause, no sequence access and no function on the engine's deny list. Layers 2 (the read-only transaction) and 3
 * (the read-only account) do not depend on this one.
 */
object QueryPolicy {
    private val common = setOf("nextval", "setval")

    private val denied: Map<Engine, Set<String>> =
        mapOf(
            Engine.POSTGRESQL to
                setOf(
                    "pg_terminate_backend",
                    "pg_cancel_backend",
                    "pg_reload_conf",
                    "pg_rotate_logfile",
                    "pg_switch_wal",
                    "pg_create_restore_point",
                    "pg_promote",
                    "pg_logical_emit_message",
                    "pg_advisory_lock",
                    "pg_advisory_lock_shared",
                    "pg_try_advisory_lock",
                    "pg_try_advisory_lock_shared",
                    "pg_advisory_xact_lock",
                    "pg_advisory_xact_lock_shared",
                    "pg_try_advisory_xact_lock",
                    "pg_try_advisory_xact_lock_shared",
                    "pg_advisory_unlock",
                    "pg_advisory_unlock_all",
                    "pg_advisory_unlock_shared",
                    "pg_notify",
                    "set_config",
                    "pg_read_file",
                    "pg_read_binary_file",
                    "pg_ls_dir",
                    "pg_stat_file",
                    "pg_file_write",
                    "lo_import",
                    "lo_export",
                    "lo_unlink",
                    "lo_create",
                    "lo_creat",
                    "lo_from_bytea",
                    "lo_put",
                    "lo_truncate",
                    "dblink",
                    "dblink_exec",
                    "dblink_connect",
                    "dblink_send_query",
                    "pg_create_physical_replication_slot",
                    "pg_create_logical_replication_slot",
                    "pg_drop_replication_slot",
                    "txid_current",
                    "pg_current_xact_id",
                    "query_to_xml",
                    "query_to_xml_and_xmlschema",
                    "cursor_to_xml",
                    "table_to_xml",
                    "table_to_xml_and_xmlschema",
                    "table_to_xmlschema",
                    "schema_to_xml",
                    "schema_to_xml_and_xmlschema",
                    "schema_to_xmlschema",
                    "database_to_xml",
                    "database_to_xml_and_xmlschema",
                    "database_to_xmlschema",
                    "ts_stat",
                    "ts_rewrite",
                    "crosstab",
                    "crosstabn",
                    "connectby",
                    "xpath_table",
                    "dblink_connect_u",
                    "dblink_open",
                    "dblink_fetch",
                    "dblink_disconnect",
                    "dblink_get_result",
                    "lo_open",
                    "lowrite",
                    "lo_get",
                    "loread",
                    "pg_ls_logdir",
                    "pg_ls_waldir",
                    "pg_ls_tmpdir",
                    "pg_ls_archive_statusdir",
                    "pg_read_server_files",
                    "pg_current_logfile",
                    "pg_log_backend_memory_contexts",
                    "pg_stat_reset",
                    "pg_stat_reset_shared",
                    "pg_stat_statements_reset",
                    "pg_wal_replay_pause",
                    "pg_wal_replay_resume",
                    "pg_backup_start",
                    "pg_backup_stop",
                    "pg_export_snapshot",
                    "pg_replication_slot_advance",
                    "pg_logical_slot_get_changes",
                    "pg_logical_slot_get_binary_changes",
                ),
            Engine.MYSQL to mysqlFamily(),
            Engine.MARIADB to mysqlFamily(),
            Engine.SQLSERVER to
                setOf(
                    "openrowset",
                    "opendatasource",
                    "openquery",
                    "openxml",
                    "xp_cmdshell",
                    "xp_regread",
                    "xp_dirtree",
                    "xp_fileexist",
                    "sp_executesql",
                    "sp_oacreate",
                    "fn_trace_gettable",
                    "fn_get_audit_file",
                    "fn_xe_file_target_read_file",
                    "fn_xe_telemetry_blob_target_read_file",
                    "fn_dump_dblog",
                    "fn_dblog",
                    "dm_os_file_exists",
                    "dm_os_enumerate_filesystem",
                    "dm_db_stats_histogram",
                    "dm_exec_sql_text",
                    "dm_exec_input_buffer",
                    "ai_generate_embeddings",
                ),
            Engine.SQLITE to setOf("load_extension", "writefile", "readfile", "edit", "fts3_tokenizer"),
            Engine.H2 to
                setOf(
                    "file_write",
                    "file_read",
                    "link_schema",
                    "csvwrite",
                    "csvread",
                    "cancel_session",
                    "abort_session",
                    "set",
                    "disk_space_used",
                ),
            // Engines without a dialect of their own: packages of Oracle that write files, open connections or wait.
            Engine.GENERIC to
                setOf("utl_http", "utl_file", "utl_tcp", "utl_smtp", "utl_inaddr", "httpuritype", "dbms_xmlgen") +
                setOf("dbms_xmlquery", "dbms_sql", "dbms_scheduler", "dbms_lock", "dbms_ldap", "dbms_pipe") +
                setOf("read_csv", "read_csv_auto", "read_parquet", "read_json", "read_text", "read_blob", "glob") +
                setOf("url", "file", "s3", "remote", "executable", "sys_context"),
        )

    /** Catalog tables that hold values of other tables, passwords or other sessions' statements. */
    private val deniedTables: Map<Engine, Set<String>> =
        mapOf(
            Engine.POSTGRESQL to
                setOf("pg_stats", "pg_statistic", "pg_stats_ext", "pg_stats_ext_exprs", "pg_statistic_ext_data") +
                setOf("pg_authid", "pg_shadow", "pg_largeobject", "pg_user_mapping", "pg_user_mappings"),
            Engine.MYSQL to mysqlTables(),
            Engine.MARIADB to mysqlTables(),
            Engine.SQLSERVER to setOf("sql_logins", "syslogins", "sysprocesses"),
            Engine.SQLITE to setOf("sqlite_stat3", "sqlite_stat4"),
        )

    private fun mysqlTables() =
        setOf("column_statistics", "column_stats", "global_priv", "innodb_ft_index_table", "innodb_ft_index_cache")

    /** The tables refused on [engine]; the generic engine refuses those of every engine. */
    private fun deniedTables(engine: Engine): Set<String> =
        if (engine == Engine.GENERIC) deniedTables.values.flatten().toSet() else deniedTables[engine].orEmpty()

    private fun mysqlFamily() =
        setOf(
            "get_lock",
            "release_lock",
            "release_all_locks",
            "is_free_lock",
            "is_used_lock",
            "load_file",
            "master_pos_wait",
            "source_pos_wait",
            "benchmark",
            "sys_exec",
            "sys_eval",
        )

    /** The functions refused on [engine]; the generic engine refuses those of every engine. */
    fun deniedFunctions(engine: Engine): Set<String> =
        common +
            if (engine == Engine.GENERIC) denied.values.flatten().toSet() else denied.getValue(engine)

    fun judge(
        classification: Classification,
        engine: Engine,
    ): Verdict {
        val facts =
            when (classification) {
                is Classification.Unparseable -> {
                    return Verdict.Refused(
                        "the statement could not be parsed (${classification.reason}); only standard read-only " +
                            "SQL is accepted, so rephrase it or split it into simpler queries",
                    )
                }

                is Classification.Parsed -> {
                    classification.facts
                }
            }
        return refusalOf(facts, engine)?.let(Verdict::Refused) ?: Verdict.Allowed(facts)
    }

    private fun refusalOf(
        facts: StatementFacts,
        engine: Engine,
    ): String? {
        val kind = facts.kind
        val deniedHere = deniedFunctions(engine)
        val deniedCall =
            facts.functions
                .flatMap { it.split('.') }
                .map(::bareName)
                .firstOrNull { it in deniedHere }
        val deniedTable = facts.tables.map { bareName(it.name) }.firstOrNull { it in deniedTables(engine) }
        return when {
            facts.statementCount != 1 -> {
                "send exactly one statement per call, not ${facts.statementCount}"
            }

            facts.conditionalComment -> {
                "MySQL conditional comments (/*! … */) are not accepted: the server would run their content"
            }

            facts.ambiguousComment -> {
                "a '--' must be followed by a space: MySQL and MariaDB do not read '--x' as a comment"
            }

            kind is StatementKind.Other -> {
                "only queries are allowed (SELECT, WITH … SELECT, VALUES, EXPLAIN of a query); this is ${kind.name}"
            }

            facts.dataModifyingCte -> {
                "a WITH clause that modifies data is not a query"
            }

            facts.selectInto -> {
                "SELECT … INTO creates or writes a table"
            }

            facts.lockingClause -> {
                "locking clauses (FOR UPDATE, FOR SHARE, lock hints…) take locks"
            }

            facts.sequenceAccess -> {
                "NEXT VALUE FOR changes a sequence"
            }

            facts.strayVerb != null -> {
                "${facts.strayVerb} starts another statement on ${engine.displayName}, even without a semicolon; " +
                    "if it is a name, quote it"
            }

            deniedTable != null -> {
                "the table $deniedTable is not allowed: it holds values copied from other tables, credentials or " +
                    "other sessions' statements"
            }

            deniedCall != null -> {
                "the function $deniedCall is not allowed on ${engine.displayName}: it changes state or reaches " +
                    "outside the database"
            }

            else -> {
                null
            }
        }
    }

    private fun bareName(function: String) = function.substringAfterLast('.').trim('"', '`', '[', ']').lowercase()
}
