# 2. Read-only enforced in three layers

Status: accepted · 2026-12-19

## Context

A read-only tool for an AI assistant must stay read-only even when the model is wrong, confused or manipulated by
text it read (ADR 6). "Only send SELECTs" is not enough: in PostgreSQL `WITH d AS (DELETE FROM t RETURNING *) SELECT *
FROM d` is a SELECT that deletes; `SELECT nextval('s')` changes state; `SELECT pg_terminate_backend(…)` or a user
function can do anything its owner can; `SELECT … INTO new_table` creates a table; a comment can hide a second
statement. No parser can know what every function does.

## Decision

Three independent layers; a statement must pass all of them:

1. **Classifier** (JSqlParser): exactly one statement; it must be a query (`SELECT`, `WITH … SELECT`, `VALUES`,
   `EXPLAIN` of a query); no data-modifying CTE, no `INTO`, no locking clause; functions on a per-engine deny list
   are rejected. Unparseable SQL is rejected, not passed through.
2. **Read-only transaction, always rolled back**: `Connection.setReadOnly(true)` plus the engine's read-only session
   where one exists (`SET TRANSACTION READ ONLY` in PostgreSQL, `START TRANSACTION READ ONLY` in MySQL/MariaDB,
   `PRAGMA query_only` in SQLite, H2's read-only mode); the transaction is rolled back after every call.
3. **A read-only database account**: the documented requirement. At start-up the server checks what it can
   (privilege queries where the engine offers them) and reports any connection whose account can write as a
   warning in `list_connections` and `--check-config`.

## Consequences

- The README states it plainly: layers 1 and 2 are defence in depth; **the guarantee is layer 3**. SQL Server, for
  example, has no read-only transaction, so there layer 3 carries more weight, and the documentation says so.
- Some harmless queries are refused (an unparseable vendor extension, a function on the deny list). The error says
  why, so the model can rephrase.
- The defence test (DESIGN, *Quality*) proves layer 2 on its own: statements that bypass layer 1 must fail and leave
  the database unchanged.

## Note, 2026-12-20: layer 2 per engine, as built and measured

The defence test runs in CI against every engine with an account that can write, and a probe reads the server's own
read-only flag from inside the gateway's transaction:

| Engine | Layer 2 as built | What the defence test sees |
|---|---|---|
| PostgreSQL | `SET TRANSACTION READ ONLY` plus pgjdbc's read-only mode, extended protocol only | every write refused by the server (`25006`) |
| MySQL | `START TRANSACTION READ ONLY` plus Connector/J's read-only connection | the driver refuses writes before they reach the server; the probe shows the server's transaction is read-only too |
| MariaDB | `START TRANSACTION READ ONLY` | every write refused by the server (`25006`) |
| SQLite | the file opened with `SQLITE_OPEN_READONLY`, plus `PRAGMA query_only` | every write refused (`SQLITE_READONLY`) |
| H2 | an embedded database is opened with `ACCESS_MODE_DATA=r` | every write refused; this holds only when the gateway is the one opening the file — for an H2 server or in-memory database only the rollback remains |
| SQL Server | none exists: the transaction is always rolled back | the writes run and are rolled back, DDL included; the checksum is unchanged |

The start-up check of layer 3 runs in the background when the server starts and writes its warnings to standard
error (the client's log); `list_connections` and `--check-config` run it again live, so they always show the current
state.

## Note, 2026-12-20: valid SQL the parser cannot read (1.0.1)

The evaluation (README, *Measured*) found two valid read-only constructs that JSqlParser 5.4, the latest release on
Maven Central, cannot parse, so layer 1 refused them: SQLite's `GLOB` operator, and a name called `sample`, which
JSqlParser reserves for Oracle's SAMPLE clause and no engine here does. No parser option covers either.

Passing them through is not an option, so layer 1 bridges them (`ParserGaps`), under these rules:

- Only text that does not parse is bridged; whatever parses is classified exactly as before.
- The gaps are found with the parser's own lexer, so strings, comments and quoted names are never touched; a `sample`
  token is quoted in its own case, and in SQLite only a bare `GLOB` token is read as `LIKE`, the same binary operator
  shape with the same operands. A name `glob` read as `LIKE` leaves the statement unparseable.
- The rewrite is used only when lexing it again gives the same tokens with just the bridged ones changed; otherwise
  the statement stays unparseable and refused (a test glues `sample` to a quoted alias to prove it).
- The rewritten text is classified and judged by the whole policy; the engine runs the text it was given.

The statement table accepts both constructs and keeps refusing every hostile statement, with variants built on them:
`GLOB` in a data-modifying CTE, after a deny-listed function, with a second statement or a locking clause; `sample`
as a CTE name that deletes, as a table written to, as an alias of `pg_terminate_backend`. When a JSqlParser release
parses a construct, its bridge is no longer reached and can go.

## Note, 2026-12-28: the parser and the engine must cut the text in the same place (1.1.0)

A review found that layer 1 judged the statement *as JSqlParser cuts it*, and that the engine may cut it elsewhere.
Where a string, a quoted name or a comment ends depends on the engine, and a write can hide in the difference:

- Oracle's `q'{…}'`, dollar quoting, nested comments, MySQL's `#` comment and line breaks that only some readers accept
  made the parser take the rest of the text, a `DELETE` and a `COMMIT` included, for part of a string or a comment.
- Transact-SQL needs no semicolon between statements: `SELECT 1 DELETE FROM t COMMIT` is three statements to SQL Server
  and was one query, with an alias called `DELETE`, to the parser. With an account that can write, that also passed
  layer 2, which on SQL Server is only a rollback.

So the text is now read first by a lexer of our own (`SqlLexer`), with the rules of the engine it is for:

- What the engine's reading leaves uncertain is refused, with the reason: a backslash before a quote where a prefix or
  a setting decides what it means, `q'…'`, `U&"…"`, `$$…$$`, nested comments, unclosed pieces, odd line breaks.
- The parser never sees the text as sent, but a rewrite in which strings are plain strings, quoted names are `"names"`
  and comments are spaces, so there is nothing left that it could cut in another place. The engine still runs the text
  it was given.
- In SQL Server, an unquoted word that starts a statement is refused wherever it is: all but a few are reserved, so
  they cannot be names.
- The functions called are taken from the lexer too, as names followed by a parenthesis: the parser's own traversal
  skips some corners (a window's `PARTITION BY`, an array index, an `ORDER BY` inside an aggregate).

`LexicalDisagreementTest` holds the cases, on every engine, and a random one: any text gets an answer, and what is
rewritten reads the same the second time.

The deny lists gained the functions that run SQL given as text or read files by other names (`schema_to_xml`,
`ts_stat`, `crosstab`, `fn_trace_gettable`…) and the catalog tables that hold values of other tables (`pg_stats`).

Layer 3's check looked only at what was granted to the account itself. It now reports what the account can do through
its roles, nested ones too, and grants on some columns only; when the engine hides a role's grants, the answer is
"unknown", never "read-only". On H2 it had never seen the grants of a plain user, and rights on whole schemas are still
not visible there.
