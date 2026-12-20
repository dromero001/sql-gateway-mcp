# SQL Gateway MCP — design

An MCP server that lets an AI assistant **explore and query any SQL database through one set of tools**, with safety
that does not depend on the model behaving: read-only by default and enforced in layers, bounded results, credentials
the model never sees, masked sensitive columns and an audit log of every query. Built as a portfolio project next to
SEPA Ledger: the same care for correctness, security and tests, on a problem every team with a database has.

Owner decisions (19/12/2026): Kotlin/JVM with JDBC; read-only in v1; its own repository (private working copy +
public portfolio copy, English with a Spanish `LEEME.md`).

## Why another database MCP server

Several exist already (for example DBHub, or Google's MCP Toolbox for Databases). This one competes on what a bank
or any careful team asks first — *what stops it from doing damage, and how do I know what it did?* — and shows it:

- read-only is **enforced**, not requested: parsed and classified SQL, a read-only transaction that is always rolled
  back, and a start-up check that warns when the database account itself can write (ADR 2);
- every limit is server-side: statement timeout, maximum rows, maximum cell and response size;
- connection secrets live in environment variables or the OS keychain; tools refer to connections by name only;
- sensitive columns (IBAN, email, national id…) can be masked by configuration (ADR 4);
- an append-only audit log records who asked what, when, and what came back (row count, not data);
- tested against real engines in CI, attacked with a corpus of hostile queries, and measured with an evaluation of
  how well a model answers questions with and without it.

## v1 scope

**Engines** (drivers bundled and tested in CI): PostgreSQL, MySQL, MariaDB, Microsoft SQL Server, SQLite, H2. Any
other database with a JDBC driver (Oracle, DB2, Snowflake…) works by dropping its driver JAR into the `drivers/`
folder, with the generic dialect; listed as *works, not tested by us*. NoSQL stores are out of scope: they do not
share SQL's model, and pretending one interface fits them would be misleading (roadmap: separate adapters with their
own tools).

**Tools** (all read-only):

| Tool | What it returns |
|---|---|
| `list_connections` | configured connection names, engine and version, read-only status and warnings |
| `list_schemas` | schemas/catalogs of a connection |
| `list_tables` | tables and views of a schema, with an optional name pattern and row-count estimate when cheap |
| `describe_table` | columns (type, nullability, default), primary key, foreign keys in and out, indexes, comment |
| `sample_rows` | the first *n* rows of a table (query built by the server with the dialect's quoting, not by the model) |
| `run_query` | the result of one read-only statement, with bind parameters, capped and masked; says when it was truncated |
| `explain_query` | the engine's execution plan for a read-only statement, where the engine offers one through JDBC |

Results come back as a compact table (column names and types, rows, `truncated`, `elapsedMs`), designed to cost the
model few tokens. Errors are typed (`NotAllowed`, `Timeout`, `TooLarge`, `UnknownConnection`, `DatabaseError` with the
engine's message) so the model can correct its query.

**Configuration**: one file (`sql-gateway.toml`) listing connections — name, JDBC URL, user, the *reference* to the
secret (`env:VAR` or `keychain:entry`, never the secret itself), limits, masking rules — plus global defaults.

**Transports**: stdio (what Claude Desktop, Claude Code and most clients use). Streamable HTTP is on the roadmap.

**Delivery**: a runnable JAR and a jpackage'd app with its own Java runtime per OS on GitHub Releases; a container
image; ready-to-paste client configuration in the README.

Out of v1 (roadmap): writes behind explicit per-connection opt-in and per-statement confirmation; Streamable HTTP with
authentication; NoSQL adapters; query history and saved queries as MCP resources.

## Architecture

Hexagonal, in Gradle modules so the build enforces the directions (same approach as SEPA Ledger):

```
domain/          pure Kotlin: ConnectionName, Limits, QueryPolicy, StatementKind, MaskingRule, ResultTable,
                 typed errors. No JDBC, no I/O.
application/     use cases (ListTables, DescribeTable, SampleRows, RunQuery, ExplainQuery…) and ports:
                 SqlClassifier, DatabaseCatalog, QueryExecutor, SecretResolver, AuditLog, Clock.
adapters/
  sqlparser/     SqlClassifier over JSqlParser: one statement, its kind, the tables it touches.
  jdbc/          DatabaseCatalog and QueryExecutor over JDBC DatabaseMetaData, one Dialect per engine
                 (quoting, read-only session, explain, row limits) and a generic fallback.
  secrets/       env: and keychain: resolvers.
  audit/         append-only JSON Lines file.
  mcp/           driving adapter: the MCP server (official Kotlin SDK), tool schemas, result formatting.
app/             configuration loading, wiring, main; `--check-config` prints what each connection can do.
architecture-tests/  Konsist: domain depends on nothing, application only on domain, adapters not on each other.
```

## Decisions (ADRs in `docs/adr/`)

1. Kotlin/JVM and JDBC as the abstraction over databases.
2. Read-only enforced in three layers, and honest about which one is the real guarantee.
3. Server-side limits on every result.
4. Masking of sensitive columns: useful, and best-effort by nature.
5. Secrets by reference, never in the configuration file or the conversation.
6. Results and database contents are data, not instructions (prompt injection through stored data).

## Quality

- Test-first, one behaviour at a time; domain and use cases tested with fakes of the ports.
- `sqlparser`: a table of statements per engine that must be accepted or rejected, including the tricky ones
  (multiple statements, comments hiding a second statement, `WITH … AS (DELETE …) SELECT`, `SELECT … INTO`,
  `SELECT … FOR UPDATE`, `COPY`, stored-procedure calls, known side-effecting functions).
- `jdbc`: integration tests against H2 and SQLite locally, and Testcontainers for PostgreSQL, MySQL, MariaDB and SQL
  Server in CI (this PC has no Docker; the CI does). The same contract test suite runs against every engine.
- **Defence test**: for each engine, hostile statements that slip past the classifier must still fail inside the
  read-only transaction, and nothing may change in the database (checked by a checksum before and after).
- MCP: protocol tests that start the server over stdio and drive it with JSON-RPC.
- **Evaluation**: a demo database (invented banking data, generated) and 20+ questions with known answers; a model
  answers with and without the server through the `skill-evals` harness of `claude-code-skills`; results published as
  measured.
- detekt, ktlint, Kover coverage and architecture tests in `check`; CI on every push; releases on tags.

## Notes from the implementation (2026-12-20)

- Errors: a sixth type, `InvalidRequest`, covers arguments the model got wrong (a missing `sql`, a mistyped parameter,
  an unknown table in `describe_table`), so they are not confused with database errors.
- `keychain:` stays on the roadmap (ADR 5, note); the container image is deferred to the next release (the release
  workflow builds the JAR and the jpackage'd app per OS).
- Every call opens its own connection; a pool is on the roadmap if the cost shows up.
- `explain_query` on SQL Server uses `SET SHOWPLAN_ALL` and takes no bind parameters.
- The per-engine reality of layer 2 and the refinements of masking are recorded as dated notes in ADRs 2, 3 and 4.
