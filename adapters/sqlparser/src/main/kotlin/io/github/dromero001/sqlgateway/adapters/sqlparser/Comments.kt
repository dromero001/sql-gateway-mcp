package io.github.dromero001.sqlgateway.adapters.sqlparser

/**
 * A lexical scan for the comments that the parser and the engine read differently: MySQL and MariaDB execute the
 * content of `/*! … */`, and read `--x` (no space after the dashes) as two minus signs, not a comment. String literals
 * and quoted identifiers are skipped, so such a sequence inside a string is not flagged.
 */
internal data class Comments(
    val conditional: Boolean,
    val ambiguousDashes: Boolean,
) {
    companion object {
        private val quotes = setOf('\'', '"', '`')

        fun scan(
            sql: String,
            mysqlFamily: Boolean,
        ): Comments = Scanner(sql, mysqlFamily).run()
    }

    private class Scanner(
        private val sql: String,
        private val mysqlFamily: Boolean,
    ) {
        private var conditional = false
        private var ambiguous = false

        fun run(): Comments {
            var index = 0
            while (index < sql.length) {
                index =
                    when {
                        sql[index] in quotes -> afterQuoted(index)
                        sql.startsWith("--", index) -> afterLineComment(index)
                        sql.startsWith("/*", index) -> afterBlockComment(index)
                        else -> index + 1
                    }
            }
            return Comments(conditional, ambiguous)
        }

        private fun afterLineComment(start: Int): Int {
            val after = sql.getOrNull(start + 2)
            val readAsComment = after == null || after.isWhitespace() || after.isISOControl()
            if (mysqlFamily && !readAsComment) ambiguous = true
            val end = sql.indexOf('\n', start)
            return if (end < 0) sql.length else end + 1
        }

        private fun afterBlockComment(start: Int): Int {
            if (sql.getOrNull(start + 2) == '!') conditional = true
            val end = sql.indexOf("*/", start + 2)
            return if (end < 0) sql.length else end + 2
        }

        private fun afterQuoted(start: Int): Int {
            val quote = sql[start]
            var index = start + 1
            while (index < sql.length) {
                val char = sql[index]
                index =
                    when {
                        mysqlFamily && char == '\\' -> index + 2
                        char == quote && sql.getOrNull(index + 1) == quote -> index + 2
                        char == quote -> return index + 1
                        else -> index + 1
                    }
            }
            return sql.length
        }
    }
}
