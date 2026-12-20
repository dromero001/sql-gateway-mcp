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
                ),
        )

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
        val deniedCall = facts.functions.map(::bareName).firstOrNull { it in deniedHere }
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
