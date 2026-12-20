package io.github.dromero001.sqlgateway.domain

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class MaskingPolicyTest {
    private val policy =
        MaskingPolicy(
            listOf(
                MaskingRule(ColumnPattern(null, "customers", "email"), Mask.Hash),
                MaskingRule(ColumnPattern(null, "*", "iban"), Mask.KeepLast(4)),
            ),
        )
    private val customers = listOf(TableRef(null, "customers", "c"))

    private fun query(
        outputs: List<OutputItem>?,
        columns: Set<ColumnRef> = emptySet(),
        tables: List<TableRef> = customers,
        aliases: Set<String> = emptySet(),
        derivedSources: Boolean = false,
    ) = StatementFacts(
        kind = StatementKind.Query,
        tables = tables,
        columns = columns,
        outputs = outputs,
        aliases = aliases,
        derivedSources = derivedSources,
    )

    private fun column(
        label: String,
        table: String? = null,
        name: String? = null,
    ) = ReportedColumn(label = label, schema = null, table = table, column = name)

    private fun col(
        name: String,
        qualifier: String? = null,
    ) = ColumnRef(qualifier, name)

    @Test
    fun `without rules nothing is masked`() {
        MaskingPolicy(emptyList()).decide(query(null), listOf(column("email", "customers", "email"))) shouldBe
            listOf(null)
    }

    @Test
    fun `a column whose reported source matches a rule is masked with that rule's mask`() {
        val facts = query(listOf(OutputItem.Star(null)))
        policy.decide(facts, listOf(column("id", "customers", "id"), column("email", "customers", "email"))) shouldBe
            listOf(null, Mask.Hash)
    }

    @Test
    fun `a renamed column is masked through the select list, whatever the driver reports`() {
        val facts = query(listOf(OutputItem.Column(col("email", "c"))), columns = setOf(col("email", "c")))
        policy.decide(facts, listOf(column("contact", "customers", "contact"))) shouldBe listOf(Mask.Hash)
    }

    @Test
    fun `an expression over a masked column is masked`() {
        val facts = query(listOf(OutputItem.Expression(setOf(col("email")))), columns = setOf(col("email")))
        policy.decide(facts, listOf(column("upper"))) shouldBe listOf(Mask.Hash)
    }

    @Test
    fun `an expression over unmasked columns is shown, even when the statement also reads a masked one`() {
        val facts =
            query(
                listOf(OutputItem.Expression(setOf(col("name"))), OutputItem.Expression(emptySet())),
                columns = setOf(col("name"), col("email")),
            )
        policy.decide(facts, listOf(column("upper"), column("count"))) shouldBe listOf(null, null)
    }

    @Test
    fun `a wildcard rule masks a column of any table`() {
        val facts =
            query(
                listOf(OutputItem.Column(col("iban"))),
                columns = setOf(col("iban")),
                tables = listOf(TableRef(null, "accounts")),
            )
        policy.decide(facts, listOf(column("iban"))) shouldBe listOf(Mask.KeepLast(4))
    }

    @Test
    fun `a qualifier that names no table of the statement is checked against all of them`() {
        val facts = query(listOf(OutputItem.Column(col("email", "x"))), columns = setOf(col("email", "x")))
        policy.decide(facts, listOf(column("email"))) shouldBe listOf(Mask.Hash)
    }

    @Test
    fun `a column of a table without rules is shown`() {
        val facts =
            query(
                listOf(OutputItem.Column(col("email", "s"))),
                columns = setOf(col("email", "s")),
                tables = listOf(TableRef(null, "suppliers", "s"), TableRef(null, "customers", "c")),
            )
        policy.decide(facts, listOf(column("email", "suppliers", "email"))) shouldBe listOf(null)
    }

    @Test
    fun `the columns of a star are shown when the driver reports them as unmasked base columns`() {
        val facts =
            query(
                listOf(OutputItem.Column(col("email")), OutputItem.Star(null)),
                columns = setOf(col("email")),
            )
        policy.decide(
            facts,
            listOf(column("email"), column("id", "customers", "id"), column("name", "customers", "name")),
        ) shouldBe listOf(Mask.Hash, null, null)
    }

    @Test
    fun `when a masked column is read through a subquery, every column the driver cannot vouch for is masked`() {
        val facts =
            query(
                listOf(OutputItem.Column(col("contact"))),
                columns = setOf(col("contact"), col("email")),
                aliases = setOf("contact"),
                derivedSources = true,
            )
        policy.decide(facts, listOf(column("contact", "customers", "contact"))) shouldBe listOf(Mask.Hash)
    }

    @Test
    fun `when positions are unknown, a plain base column reported by the driver is still shown`() {
        val facts = query(outputs = null, columns = setOf(col("email"), col("id")))
        policy.decide(facts, listOf(column("id", "customers", "id"), column("e"))) shouldBe listOf(null, Mask.Hash)
    }

    @Test
    fun `when several masked columns could be the source, the strongest mask wins`() {
        val facts = query(outputs = null, columns = setOf(col("email"), col("iban")))
        policy.decide(facts, listOf(column("x"))) shouldBe listOf(Mask.Hash)
    }

    @Test
    fun `positions are not trusted when the select list does not line up with the reported columns`() {
        val facts =
            query(
                listOf(OutputItem.Star(null), OutputItem.Star("c")),
                columns = setOf(col("email")),
            )
        policy.decide(facts, listOf(column("a"), column("b"))) shouldBe listOf(Mask.Hash, Mask.Hash)
    }

    @Test
    fun `the driver cannot vouch for a column of a set operation, whose source it reports from the first query only`() {
        val facts = query(outputs = null, columns = setOf(col("name"), col("email"))).copy(combinesQueries = true)
        policy.decide(facts, listOf(column("name", "customers", "name"))) shouldBe listOf(Mask.Hash)
    }

    @Test
    fun `when the driver reports no source, the label is taken as a column of the statement's tables`() {
        val facts = query(listOf(OutputItem.Star(null)))
        policy.decide(facts, listOf(column("id"), column("email"), column("iban"))) shouldBe
            listOf(null, Mask.Hash, Mask.KeepLast(4))
    }
}
