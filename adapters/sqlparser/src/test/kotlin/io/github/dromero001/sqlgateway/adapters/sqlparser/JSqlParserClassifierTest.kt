package io.github.dromero001.sqlgateway.adapters.sqlparser

import io.github.dromero001.sqlgateway.domain.Classification
import io.github.dromero001.sqlgateway.domain.ColumnRef
import io.github.dromero001.sqlgateway.domain.Engine
import io.github.dromero001.sqlgateway.domain.OutputItem
import io.github.dromero001.sqlgateway.domain.StatementFacts
import io.github.dromero001.sqlgateway.domain.StatementKind
import io.github.dromero001.sqlgateway.domain.TableRef
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test

class JSqlParserClassifierTest {
    private val classifier = JSqlParserClassifier()

    private fun facts(
        sql: String,
        engine: Engine = Engine.POSTGRESQL,
    ): StatementFacts = classifier.classify(sql, engine).shouldBeInstanceOf<Classification.Parsed>().facts

    @Test
    fun `it reports the tables read, with their schema and alias`() {
        facts("SELECT c.email FROM crm.customers c JOIN accounts a ON a.customer_id = c.id").tables shouldContainExactly
            listOf(TableRef("crm", "customers", "c"), TableRef(null, "accounts", "a"))
    }

    @Test
    fun `it reports every column referenced, wherever it appears`() {
        facts("SELECT c.name FROM customers c WHERE c.email LIKE ? ORDER BY id").columns shouldBe
            setOf(ColumnRef("c", "name"), ColumnRef("c", "email"), ColumnRef(null, "id"))
    }

    @Test
    fun `it reports the select list item by item`() {
        val facts = facts("SELECT *, upper(name) AS n, c.id, (SELECT max(email) FROM accounts) FROM customers c")
        facts.outputs shouldBe
            listOf(
                OutputItem.Star(null),
                OutputItem.Expression(setOf(ColumnRef(null, "name"))),
                OutputItem.Column(ColumnRef("c", "id")),
                OutputItem.Expression(setOf(ColumnRef(null, "email"))),
            )
        facts.outputs!!.size shouldBe 4
        facts.aliases shouldBe setOf("n")
    }

    @Test
    fun `a qualified star keeps its qualifier`() {
        facts("SELECT c.* FROM customers c").outputs shouldBe listOf(OutputItem.Star("c"))
    }

    @Test
    fun `names of CTEs are not tables, and reading one is a derived source`() {
        val facts = facts("WITH x AS (SELECT email FROM customers) SELECT * FROM x")
        facts.tables shouldBe listOf(TableRef(null, "customers"))
        facts.derivedSources shouldBe true
    }

    @Test
    fun `a subquery in FROM is a derived source, one in WHERE is not`() {
        facts("SELECT e FROM (SELECT email AS e FROM customers) s").derivedSources shouldBe true
        facts("SELECT id FROM customers WHERE id IN (SELECT customer_id FROM accounts)").derivedSources shouldBe false
        facts("SELECT * FROM generate_series(1, 3)").derivedSources shouldBe true
    }

    @Test
    fun `column names given by a CTE or a derived table count as aliases`() {
        facts("WITH x(a) AS (SELECT email FROM customers) SELECT a FROM x").aliases shouldContainAll listOf("a")
        facts("SELECT b FROM (SELECT email FROM customers) AS s(b)").aliases shouldContainAll listOf("b")
    }

    @Test
    fun `a set operation is reported, and its output positions are left unknown`() {
        val facts = facts("SELECT name FROM customers UNION ALL SELECT email FROM customers")
        facts.combinesQueries shouldBe true
        facts.outputs shouldBe null
    }

    @Test
    fun `functions are reported wherever they are called, with their schema`() {
        facts("SELECT lower(name) FROM customers WHERE pg_catalog.length(name) > coalesce(?, 0)").functions shouldBe
            setOf("lower", "pg_catalog.length", "coalesce")
        facts("SELECT * FROM dblink('h', 'SELECT 1') AS t(a int)").functions shouldContainAll listOf("dblink")
    }

    @Test
    fun `quoted identifiers are reported without their quotes`() {
        facts("""SELECT "Email" FROM "Crm"."Customers"""").let {
            it.tables shouldBe listOf(TableRef("Crm", "Customers"))
            it.columns shouldBe setOf(ColumnRef(null, "Email"))
        }
        facts("SELECT [email] FROM [dbo].[customers]", Engine.SQLSERVER).tables shouldBe
            listOf(TableRef("dbo", "customers"))
        facts("SELECT `email` FROM `customers`", Engine.MYSQL).columns shouldBe setOf(ColumnRef(null, "email"))
    }

    @Test
    fun `EXPLAIN of a query is its own kind`() {
        facts("EXPLAIN SELECT 1").kind shouldBe StatementKind.ExplainOfQuery
        facts("EXPLAIN ANALYZE SELECT 1").kind shouldBe StatementKind.ExplainOfQuery
        facts("SELECT 1").kind shouldBe StatementKind.Query
    }

    @Test
    fun `other statements are named in words`() {
        facts("CREATE TABLE x (i INT)").kind shouldBe StatementKind.Other("CREATE TABLE")
        facts("DELETE FROM x").kind shouldBe StatementKind.Other("DELETE")
    }

    @Test
    fun `a name the parser takes for a keyword is reported as the name it is, in its own case`() {
        val facts = facts("SELECT Sample, sample.id AS sample FROM sample")
        facts.columns shouldBe setOf(ColumnRef(null, "Sample"), ColumnRef("sample", "id"))
        facts.tables shouldBe listOf(TableRef(null, "sample"))
        facts.aliases shouldBe setOf("sample")
    }

    @Test
    fun `the keyword-named name is only read as one outside strings, comments and quoted names`() {
        val facts = facts("""SELECT 'sample' AS sample, "sample" FROM customers -- sample""")
        facts.outputs shouldBe listOf(OutputItem.Expression(emptySet()), OutputItem.Column(ColumnRef(null, "sample")))
        facts.aliases shouldBe setOf("sample")
    }

    @Test
    fun `a keyword-named name glued to a quoted one stays unparseable, never read as one longer name`() {
        // PostgreSQL reads this as the column sample with the alias x; quoting sample alone would glue the two.
        classifier
            .classify("""SELECT sample"x" FROM customers""", Engine.POSTGRESQL)
            .shouldBeInstanceOf<Classification.Unparseable>()
    }

    @Test
    fun `SQLite's GLOB is read as the operator it is, with the columns on both sides`() {
        val facts = facts("SELECT id FROM customers WHERE name NOT GLOB upper(email) OR name GLOB ?", Engine.SQLITE)
        facts.kind shouldBe StatementKind.Query
        facts.columns shouldBe setOf(ColumnRef(null, "id"), ColumnRef(null, "name"), ColumnRef(null, "email"))
        facts.functions shouldBe setOf("upper")
    }

    @Test
    fun `GLOB is only read as the operator outside strings and quoted names`() {
        val facts = facts("""SELECT 'GLOB' AS "glob" FROM customers WHERE name GLOB 'a*'""", Engine.SQLITE)
        facts.outputs shouldBe listOf(OutputItem.Expression(emptySet()))
        facts.aliases shouldBe setOf("glob")
        facts.columns shouldBe setOf(ColumnRef(null, "name"))
    }

    @Test
    fun `a parse error is reported in one short line, without echoing the statement`() {
        val reason =
            classifier
                .classify("SELECT secret_value FROM FROM nowhere", Engine.H2)
                .shouldBeInstanceOf<Classification.Unparseable>()
                .reason
        reason.lines().size shouldBe 1
        reason shouldNotContain "secret_value"
    }
}
