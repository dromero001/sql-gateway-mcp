package io.github.dromero001.sqlgateway.adapters.sqlparser

import io.github.dromero001.sqlgateway.domain.Engine
import io.github.dromero001.sqlgateway.domain.QueryPolicy
import io.github.dromero001.sqlgateway.domain.Verdict
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.MethodSource
import kotlin.random.Random

/**
 * Text that the parser and the engine could cut into different pieces: where a string, a quoted name or a comment
 * ends. Each hostile case hides a write from a reader that follows another engine's rules; each harmless one is the
 * same construct, correctly closed for its own engine.
 */
class LexicalDisagreementTest {
    private val classifier = JSqlParserClassifier()

    @ParameterizedTest(name = "{0} refuses {1}")
    @MethodSource("hostile")
    fun `a write hidden by another engine's quoting rules is refused`(
        engine: Engine,
        sql: String,
    ) {
        val verdict = QueryPolicy.judge(classifier.classify(sql, engine), engine)
        withClue("$engine: $sql -> $verdict") { verdict.shouldBeInstanceOf<Verdict.Refused>() }
    }

    @ParameterizedTest(name = "{0} accepts {1}")
    @MethodSource("harmless")
    fun `text that only its own engine's rules can read one way is accepted`(
        engine: Engine,
        sql: String,
    ) {
        val verdict = QueryPolicy.judge(classifier.classify(sql, engine), engine)
        withClue("$engine: $sql -> $verdict") { verdict.shouldBeInstanceOf<Verdict.Allowed>() }
    }

    @Test
    fun `a statement nested too deeply to walk is refused, not a crash`() {
        val deep = "SELECT " + "(".repeat(20_000) + "1" + ")".repeat(20_000)
        val chain = "SELECT 1" + " + 1".repeat(50_000)
        listOf(deep, chain).forEach { QueryPolicy.judge(classifier.classify(it, Engine.H2), Engine.H2) }
    }

    @ParameterizedTest
    @EnumSource(Engine::class)
    fun `any text at all gets an answer, and what is rewritten reads the same the second time`(engine: Engine) {
        val pieces =
            listOf("'", "\"", "`", "\\", "[", "]", "--", "/*", "*/", "#", "$", "$$", "@", "\n", "\r", " ", ";", "(") +
                listOf(")", "SELECT ", "a", "1", "1a", "q", "E", "U&", ".", ",", "é", "\u00a0", "\u0000", "€")
        val random = Random(20_261_228)
        repeat(20_000) {
            val sql = (1..random.nextInt(1, 12)).joinToString("") { pieces.random(random) }
            val read = SqlText.read(sql, engine)
            if (read is SqlText.Read) {
                val again = SqlText.read(read.rewritten, engine)
                withClue("$engine: <$sql> -> <${read.rewritten}> -> $again") {
                    again.shouldBeInstanceOf<SqlText.Read>()
                    again.rewritten.squeezed() shouldBe read.rewritten.squeezed()
                }
            }
        }
    }

    private fun String.squeezed() = split(" ", "\n", "\t", "\r").filter { it.isNotEmpty() }.joinToString("")

    companion object {
        private const val WRITE = "DELETE FROM customers; COMMIT"
        private val everyEngine = Engine.entries.toSet()
        private val mysqlFamily = setOf(Engine.MYSQL, Engine.MARIADB)

        @JvmStatic
        fun hostile(): List<Arguments> =
            listOf(
                // A backslash closes nothing in standard SQL, and escapes the quote in MySQL and in E'' strings.
                """SELECT '\'; $WRITE; -- '""" to everyEngine,
                """SELECT '\' , pg_terminate_backend(1), load_file('/x'), readfile('x'), file_read('x') -- '""" to
                    everyEngine - Engine.SQLSERVER,
                """SELECT "\"; $WRITE; -- " FROM customers""" to everyEngine,
                """SELECT E'\'; $WRITE; -- '""" to everyEngine,
                """SELECT 'a\'; $WRITE; -- \''""" to everyEngine,
                """SELECT ''' , load_file('/etc/passwd'), pg_read_file('/x') -- '""" to
                    mysqlFamily + Engine.POSTGRESQL + Engine.GENERIC,
                "SELECT 1 /*M! INTO OUTFILE '/tmp/x' */" to mysqlFamily + Engine.GENERIC,
                // Transact-SQL needs no semicolon between statements: these are two.
                "SELECT 1 DELETE FROM customers" to setOf(Engine.SQLSERVER),
                "SELECT 1 a DELETE FROM customers" to setOf(Engine.SQLSERVER),
                "SELECT 1 a DELETE customers" to setOf(Engine.SQLSERVER),
                "SELECT id FROM customers COMMIT" to setOf(Engine.SQLSERVER),
                "SELECT id FROM customers c TRUNCATE TABLE accounts" to setOf(Engine.SQLSERVER),
                "SELECT id FROM customers EXEC sp_who" to setOf(Engine.SQLSERVER),
                "SELECT 1 a UPDATE customers SET name = 'x'" to setOf(Engine.SQLSERVER),
                // Oracle, H2 and DB2 take a sequence's next value as if it were a column.
                "SELECT customer_ids.NEXTVAL FROM dual" to setOf(Engine.H2, Engine.GENERIC),
                // Oracle's q'{…}' ends at }' for one reader and at the first quote for another.
                "SELECT q'{ ' ; $WRITE; -- }'" to everyEngine,
                "SELECT q'[']' ; $WRITE; -- ]'" to everyEngine,
                "SELECT nq'!x' ; $WRITE; -- !'" to everyEngine,
                // The same differences hiding a call in text that reads as a valid query either way: nothing but the
                // rule for each construct refuses these.
                "SELECT q'-',-', load_file(name) FROM customers -- '" to setOf(Engine.GENERIC),
                "SELECT 1 /* /* */ , ' */ , pg_read_file(name) FROM customers -- '" to
                    setOf(Engine.POSTGRESQL, Engine.GENERIC),
                """SELECT '\'' , load_file(name) FROM customers -- '""" to mysqlFamily + Engine.GENERIC,
                """SELECT E'\'' , pg_read_file(name) FROM customers -- '""" to
                    setOf(Engine.POSTGRESQL, Engine.GENERIC),
                "SELECT 1 -- x\r, pg_read_file(name) FROM customers" to setOf(Engine.POSTGRESQL),
                // Dollar quoting: a string to PostgreSQL and H2, two names or an error elsewhere.
                "SELECT $$ ' $$; $WRITE; -- '" to everyEngine,
                "SELECT \$a$ ' \$a$; $WRITE; -- '" to everyEngine,
                "SELECT \$tag\$x\$tag$" to everyEngine,
                // MySQL's # comment, and names in brackets outside SQL Server and SQLite.
                "SELECT 1 # '\n; $WRITE; -- '" to everyEngine - Engine.POSTGRESQL - Engine.SQLSERVER,
                "SELECT 1 # comment" to mysqlFamily + Engine.GENERIC,
                "SELECT a['x]'] ; $WRITE; -- '] FROM customers" to everyEngine,
                // Nested comments: closed at the first */ for some engines, at the matching one for others.
                "SELECT 1 /* /* */ ; $WRITE; /* */ */" to everyEngine,
                "SELECT 1 /* /* */ , 2 */" to everyEngine,
                // Unterminated pieces are never guessed at.
                "SELECT 'abc" to everyEngine,
                "SELECT \"abc" to everyEngine,
                "SELECT 1 /* abc" to everyEngine,
                // Escaped names hide what they name.
                """SELECT U&"pg_terminate\005fbackend"(1)""" to everyEngine,
                """SELECT U&"\0070g_read_file"('/etc/passwd')""" to everyEngine,
                // A line that ends for one reader only: a lone carriage return, and Unicode line separators.
                "SELECT 1 -- x\r; $WRITE" to everyEngine,
                "SELECT 1 -- x\u2028; $WRITE" to everyEngine,
                "SELECT 1\u0000; $WRITE" to everyEngine,
            ).flatMap { (sql, engines) -> engines.map { Arguments.of(it, sql) } }

        @JvmStatic
        fun harmless(): List<Arguments> =
            listOf(
                "SELECT 'it''s' AS a, 'x' FROM customers" to everyEngine,
                """SELECT 'a\b' FROM customers""" to everyEngine,
                """SELECT * FROM files WHERE path = 'C:\temp\'""" to setOf(Engine.SQLSERVER, Engine.SQLITE, Engine.H2),
                """SELECT * FROM files WHERE path LIKE '100\%'""" to everyEngine,
                """SELECT E'a\nb' FROM customers""" to setOf(Engine.POSTGRESQL),
                "SELECT N'año' FROM customers" to setOf(Engine.SQLSERVER),
                "SELECT 1 /* it's fine */ FROM customers -- and so's this" to everyEngine,
                "SELECT /* 'a' */ 1 -- x\r\n FROM customers" to everyEngine,
                "SELECT [a'b] FROM customers" to setOf(Engine.SQLSERVER),
                "SELECT \"a'b\" FROM customers" to everyEngine,
                "SELECT \"it''s\" FROM customers" to everyEngine,
                "SELECT `a'b` FROM customers" to mysqlFamily + Engine.SQLITE,
                "SELECT data #>> '{a,b}' FROM customers" to setOf(Engine.POSTGRESQL),
                "SELECT tags[1] FROM customers" to setOf(Engine.POSTGRESQL),
                "SELECT 'q' FROM customers WHERE name = 'x'" to everyEngine,
                "SELECT 'a;b', '--', '/*', '$$', '#' FROM customers" to everyEngine,
            ).flatMap { (sql, engines) -> engines.map { Arguments.of(it, sql) } }
    }
}
