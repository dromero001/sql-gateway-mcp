package io.github.dromero001.sqlgateway.domain

/** A table or view of a schema, with a row-count estimate when the engine offers one cheaply. */
data class TableSummary(
    val schema: String?,
    val name: String,
    val type: String,
    val estimatedRows: Long? = null,
    val comment: String? = null,
)

/** Everything `describe_table` reports about a table. */
data class TableDescription(
    val schema: String?,
    val name: String,
    val type: String,
    val columns: List<ColumnInfo>,
    val primaryKey: List<String> = emptyList(),
    val foreignKeysOut: List<ForeignKey> = emptyList(),
    val foreignKeysIn: List<ForeignKey> = emptyList(),
    val indexes: List<IndexInfo> = emptyList(),
    val comment: String? = null,
)

data class ColumnInfo(
    val name: String,
    val type: String,
    val nullable: Boolean?,
    val default: String? = null,
    val comment: String? = null,
)

/** A foreign key from [fromTable] ([fromColumns]) to [toTable] ([toColumns]). */
data class ForeignKey(
    val name: String?,
    val fromSchema: String?,
    val fromTable: String,
    val fromColumns: List<String>,
    val toSchema: String?,
    val toTable: String,
    val toColumns: List<String>,
)

data class IndexInfo(
    val name: String,
    val columns: List<String>,
    val unique: Boolean,
)
