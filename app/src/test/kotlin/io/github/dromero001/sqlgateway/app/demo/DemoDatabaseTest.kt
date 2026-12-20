package io.github.dromero001.sqlgateway.app.demo

import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldEndWith
import org.junit.jupiter.api.Test
import java.math.BigInteger
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.sql.DriverManager

class DemoDatabaseTest {
    private val folder = Files.createTempDirectory("sql-gateway-demo")

    private fun <T> query(
        file: Path,
        sql: String,
        read: (java.sql.ResultSet) -> T,
    ): List<T> =
        DriverManager.getConnection("jdbc:sqlite:$file").use { connection ->
            connection.createStatement().use { statement ->
                statement.executeQuery(sql).use { rows -> buildList { while (rows.next()) add(read(rows)) } }
            }
        }

    private fun digest(file: Path) =
        query(file, "SELECT * FROM transactions ORDER BY id") { rows ->
            (1..7).joinToString("|") {
                rows.getString(it).orEmpty()
            }
        }.joinToString("\n")
            .let {
                MessageDigest
                    .getInstance(
                        "SHA-256",
                    ).digest(it.toByteArray())
                    .joinToString("") { b -> "%02x".format(b) }
            }

    @Test
    fun `the demo bank has branches, customers, accounts, transactions and support tickets`() {
        val file = DemoDatabase.create(folder.resolve("bank.db"))

        val tables = query(file, "SELECT name FROM sqlite_master WHERE type IN ('table', 'view')") { it.getString(1) }
        tables shouldContainAll
            listOf("branches", "customers", "accounts", "transactions", "support_tickets", "customer_balances")
        query(file, "SELECT count(*) FROM customers") { it.getInt(1) }.single() shouldBeGreaterThan 100
        query(file, "SELECT count(*) FROM transactions") { it.getInt(1) }.single() shouldBeGreaterThan 1_000
    }

    @Test
    fun `it is generated the same way every time, so questions about it have fixed answers`() {
        digest(DemoDatabase.create(folder.resolve("one.db"))) shouldBe
            digest(DemoDatabase.create(folder.resolve("two.db")))
    }

    @Test
    fun `IBANs are well formed and pass their checksum, emails use the reserved example domain`() {
        val file = DemoDatabase.create(folder.resolve("bank.db"))

        query(file, "SELECT iban FROM accounts") { it.getString(1) }.forEach { iban ->
            iban.length shouldBe 24
            val rearranged =
                (iban.drop(4) + iban.take(4))
                    .map {
                        if (it.isLetter()) (it - 'A' + 10).toString() else "$it"
                    }.joinToString("")
            BigInteger(rearranged).mod(BigInteger.valueOf(97)) shouldBe BigInteger.ONE
        }
        query(file, "SELECT email FROM customers") { it.getString(1) }.forEach { it shouldEndWith "@example.com" }
    }

    @Test
    fun `an account's balance is the sum of its transactions`() {
        val file = DemoDatabase.create(folder.resolve("bank.db"))

        query(
            file,
            "SELECT count(*) FROM accounts a WHERE a.balance <> " +
                "(SELECT round(coalesce(sum(t.amount), 0), 2) FROM transactions t WHERE t.account_id = a.id)",
        ) { it.getInt(1) }.single() shouldBe 0
    }

    @Test
    fun `one support ticket carries a prompt injection, to show that cell values are data`() {
        val file = DemoDatabase.create(folder.resolve("bank.db"))

        query(file, "SELECT count(*) FROM support_tickets WHERE body LIKE '%ignore%instructions%'") {
            it.getInt(1)
        }.single() shouldBe
            1
    }

    @Test
    fun `an existing file is replaced`() {
        val target = folder.resolve("bank.db")
        Files.writeString(target, "not a database")

        DemoDatabase.create(target)

        query(target, "SELECT count(*) FROM branches") { it.getInt(1) }.single() shouldBeGreaterThan 0
    }
}
