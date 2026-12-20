package io.github.dromero001.sqlgateway.domain

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test

class QueryPolicyTest {
    private val select = StatementFacts(kind = StatementKind.Query)

    private fun refusal(
        classification: Classification,
        engine: Engine = Engine.POSTGRESQL,
    ) = QueryPolicy.judge(classification, engine).shouldBeInstanceOf<Verdict.Refused>().reason

    @Test
    fun `a single plain query is allowed`() {
        QueryPolicy.judge(Classification.Parsed(select), Engine.POSTGRESQL) shouldBe Verdict.Allowed(select)
        val explain = select.copy(kind = StatementKind.ExplainOfQuery)
        QueryPolicy.judge(Classification.Parsed(explain), Engine.POSTGRESQL) shouldBe Verdict.Allowed(explain)
    }

    @Test
    fun `unparseable SQL is refused, never passed through`() {
        refusal(Classification.Unparseable("Encountered unexpected token")) shouldContain "could not be parsed"
    }

    @Test
    fun `more than one statement is refused`() {
        refusal(Classification.Parsed(select.copy(statementCount = 2))) shouldContain "exactly one statement"
    }

    @Test
    fun `a statement that is not a query is refused and named`() {
        refusal(Classification.Parsed(select.copy(kind = StatementKind.Other("DELETE")))) shouldContain "DELETE"
    }

    @Test
    fun `a query that writes or locks is refused`() {
        refusal(Classification.Parsed(select.copy(dataModifyingCte = true))) shouldContain "WITH"
        refusal(Classification.Parsed(select.copy(selectInto = true))) shouldContain "INTO"
        refusal(Classification.Parsed(select.copy(lockingClause = true))) shouldContain "lock"
        refusal(Classification.Parsed(select.copy(sequenceAccess = true))) shouldContain "sequence"
    }

    @Test
    fun `a MySQL conditional comment is refused, because the server would run its content`() {
        refusal(Classification.Parsed(select.copy(conditionalComment = true)), Engine.MYSQL) shouldContain "/*!"
    }

    @Test
    fun `a double dash that MySQL would not read as a comment is refused`() {
        refusal(Classification.Parsed(select.copy(ambiguousComment = true)), Engine.MARIADB) shouldContain "--"
    }

    @Test
    fun `a function on the engine's deny list is refused, matched without case or schema`() {
        refusal(Classification.Parsed(select.copy(functions = setOf("pg_catalog.NEXTVAL")))) shouldContain "nextval"
        refusal(Classification.Parsed(select.copy(functions = setOf("sleep", "get_lock"))), Engine.MYSQL) shouldContain
            "get_lock"
        refusal(Classification.Parsed(select.copy(functions = setOf("load_extension"))), Engine.SQLITE) shouldContain
            "load_extension"
    }

    @Test
    fun `the deny list depends on the engine`() {
        val readFile = Classification.Parsed(select.copy(functions = setOf("pg_read_file")))
        QueryPolicy.judge(readFile, Engine.H2).shouldBeInstanceOf<Verdict.Allowed>()
        QueryPolicy.judge(readFile, Engine.POSTGRESQL).shouldBeInstanceOf<Verdict.Refused>()
    }

    @Test
    fun `the generic engine denies the functions of every engine, since it could be any of them`() {
        listOf("pg_terminate_backend", "load_file", "openrowset", "load_extension", "file_write").forEach { function ->
            QueryPolicy
                .judge(Classification.Parsed(select.copy(functions = setOf(function))), Engine.GENERIC)
                .shouldBeInstanceOf<Verdict.Refused>()
        }
    }

    @Test
    fun `every tested engine has a deny list`() {
        Engine.entries.forEach { engine -> QueryPolicy.deniedFunctions(engine).isNotEmpty() shouldBe true }
    }
}
