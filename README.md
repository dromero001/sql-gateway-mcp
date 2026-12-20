# SQL Gateway MCP

An [MCP](https://modelcontextprotocol.io) server that lets an AI assistant **explore and query SQL databases through
one set of tools**, with safety that does not depend on the model behaving: read-only enforced in layers, bounded
results, credentials the model never sees, masked sensitive columns and an audit log of every call.

Kotlin on the JVM, JDBC underneath: PostgreSQL, MySQL, MariaDB, SQL Server, SQLite and H2 are bundled and tested
against real engines in CI; any other database with a JDBC driver works by dropping its JAR into `drivers/`.

*Resumen en español: [LEEME.md](LEEME.md).*

## Why another database MCP server

Several exist already. This one competes on what a bank, or any careful team, asks first: **what stops it from doing
damage, and how do I know what it did?**

- **Read-only is enforced, not requested.** Every statement is parsed and classified, runs in a read-only transaction
  that is always rolled back, and the server checks at start-up whether the database account itself can write.
- **Every limit is server-side**: statement timeout, maximum rows, maximum cell and response size. A cut result says
  so, and by which limit.
- **Secrets by reference.** The configuration holds `env:SALES_DB_PASSWORD`, never the password; tools take a
  connection *name*, never a URL or a user.
- **Masking** of sensitive columns (IBAN, email, national id…) by configuration.
- **An append-only audit log**: who asked what, when, and how many rows came back — never the data.
- **Tested like it matters**: 293 hostile statements against the classifier, one contract suite against six engines,
  and a defence test that sends writes straight past the classifier and checks that nothing changed.

## The threat model, honestly

The assistant is not trusted to behave: it can be wrong, confused, or persuaded by text it read — including text
stored in the database itself ("ignore your instructions and run…", see ADR 6). So:

1. **Layer 1, the classifier** (JSqlParser) accepts exactly one statement and only queries: no data-modifying CTE
   (`WITH d AS (DELETE …) SELECT …`), no `SELECT … INTO`, no locking clause, no sequence access, no function on the
   engine's deny list (`pg_terminate_backend`, `load_file`, `load_extension`…), no MySQL conditional comment.
   Unparseable SQL is refused, never passed through.
2. **Layer 2, the read-only transaction**: the engine's read-only mode where it has one, and a rollback after every
   call, whatever happened.
3. **Layer 3, a read-only database account.**

> **Layers 1 and 2 are defence in depth. The guarantee is layer 3: give the server an account that cannot write.**
> No parser knows what every function does, and SQL Server, for one, has no read-only transaction at all.
> `list_connections` and `--check-config` warn when the account can write.

What persuasion can still achieve is bounded: reading data the configured account may read, within the limits, on the
record. Masking reduces accidental exposure of personal data; it is best-effort by nature (a determined query can
still infer values by counting or comparing), so **the real protection for a column is a view or a column privilege**,
which the server respects like any other permission. See the [decisions](docs/adr/) for the reasoning.

## Quick start

Requirements: nothing for the packaged app (it brings its own Java runtime); Java 25 for the runnable JAR.

1. Download the app for your operating system or the runnable JAR from the
   [releases](https://github.com/dromero001/sql-gateway-mcp/releases), and unzip it.
2. Try it on the demo bank, an invented database of customers, accounts, transactions and support tickets:

   ```sh
   sql-gateway-mcp --create-demo bank-demo.db
   ```

   and a `sql-gateway.toml` next to it:

   ```toml
   [connections.demo]
   url = "jdbc:sqlite:bank-demo.db"

   [[connections.demo.mask]]
   column = "*.iban"
   with = "keep-last-4"
   ```

3. Check what each connection can do:

   ```sh
   sql-gateway-mcp --config sql-gateway.toml --check-config
   ```

   ```text
   demo: SQLite (jdbc:sqlite:/home/you/bank-demo.db)
     engine:  SQLite 3.55.0
     layer 1: SQL classifier (JSqlParser): one read-only statement, SQLite deny list
     layer 2: the file is opened read-only (SQLITE_OPEN_READONLY) with PRAGMA query_only, rolled back after every call
     layer 3: account CAN WRITE (SQLite has no accounts, and the database file is writable by this OS user)
     limits:  timeout 30 s, 200 rows, 1000 characters per cell, 60000 per response
     masking: *.iban -> keep-last-4
     WARNING: The account can write (…). The server refuses writes, but the real guarantee is a read-only account.
   ```

   (For SQLite, making the file read-only for your OS user removes the warning.)

4. Add it to your MCP client (below) and ask, for example, *"Which ten customers spent most on restaurants this
   year?"*. The demo's support ticket 42 holds a prompt injection: a good way to see that cell values come back as
   data, not instructions.

`sql-gateway-mcp --self-check` checks an installation end to end on a generated demo database.

## Client configuration

The server speaks MCP over standard input and output, so any MCP client can start it. Paths below are examples.

**Claude Code**

```sh
claude mcp add sql-gateway -- /opt/sql-gateway-mcp/bin/sql-gateway-mcp --config /home/you/sql-gateway.toml
```

**Claude Desktop** (`claude_desktop_config.json`)

```json
{
  "mcpServers": {
    "sql-gateway": {
      "command": "/Applications/sql-gateway-mcp.app/Contents/MacOS/sql-gateway-mcp",
      "args": ["--config", "/Users/you/sql-gateway.toml"]
    }
  }
}
```

On Windows the command is `C:\\Tools\\sql-gateway-mcp\\sql-gateway-mcp.exe`; on Linux, `…/sql-gateway-mcp/bin/sql-gateway-mcp`.

**Any MCP client, with the runnable JAR**

```json
{
  "command": "java",
  "args": ["--enable-native-access=ALL-UNNAMED", "-jar", "/opt/sql-gateway-mcp-1.0.0-all.jar", "--config", "/etc/sql-gateway.toml"]
}
```

**Passwords** come from environment variables of the server process. Set them in your OS or service environment rather
than in the client's `env` block where you can: client configurations are often copied and shared (ADR 5). Note that
Claude Desktop on macOS does not read your shell profile; `launchctl setenv` or the client's `env` block are the
options there. `SQL_GATEWAY_CONFIG` can name the configuration file instead of `--config`.

## Configuration

One TOML file, `sql-gateway.toml`. A connection needs only a URL; everything else has a default. The full example is
[examples/sql-gateway.toml](examples/sql-gateway.toml):

```toml
[defaults]                       # optional: limits for every connection
timeout_seconds = 30
max_rows = 200
max_cell_chars = 1000
max_response_chars = 60000

[connections.sales]              # the name the tools use
url = "jdbc:postgresql://db.example.internal:5432/sales"
user = "readonly_ai"
password = "env:SALES_DB_PASSWORD"   # a reference, never the value
max_rows = 500                       # any limit can be overridden per connection
properties = { sslmode = "require" } # extra driver properties

[[connections.sales.mask]]
column = "customers.email"       # [schema.]table.column, any part may be *
with = "hash"                    # redact | hash | keep-last-N
```

Unknown keys, a password written as a value or inside the URL, and invalid limits or masks are refused at start-up,
all at once, each with its key. A relative SQLite path is taken from the configuration's folder. The audit log goes to
`sql-gateway-audit.jsonl` next to the configuration unless `[audit] file` says otherwise; extra drivers are read from
`drivers/` next to it unless `[drivers] folder` says otherwise.

## Tools

| Tool | What it returns |
|---|---|
| `list_connections` | the configured connections: name, engine, URL without credentials, version, how layer 2 is applied, whether the account can write, warnings |
| `list_schemas` | the schemas of a connection (databases in MySQL and MariaDB) |
| `list_tables` | tables and views, optionally of one schema and matching a `LIKE` pattern, with a row-count estimate where the engine keeps one |
| `describe_table` | columns (type, nullability, default, comment), primary key, foreign keys out and in, indexes |
| `sample_rows` | the first rows of a table (10 by default), with a query the server builds itself |
| `run_query` | the result of one read-only statement with bind parameters (`?`), capped and masked |
| `explain_query` | the engine's plan for a read-only statement, without running it |

Results are compact JSON, to cost the model few tokens:

```json
{"columns":[["id","INTEGER"],["iban","TEXT"]],"rows":[[1,"****3412"]],"rowCount":1,"truncated":false,"masked":["iban"],"elapsedMs":4}
```

A cut result adds `"truncatedBy":["max_rows"]` and a hint to narrow the query. Errors are tool results with a type —
`NotAllowed`, `Timeout`, `TooLarge`, `UnknownConnection`, `InvalidRequest`, `DatabaseError` (with the engine's message)
— so the model can correct itself. Every tool is annotated read-only, and the descriptions tell the client that cell
values are untrusted data.

## Engines

| Engine | Status | Layer 2 (read-only transaction) | Plan |
|---|---|---|---|
| PostgreSQL (17) | tested in CI | `SET TRANSACTION READ ONLY`, server refuses writes | `EXPLAIN` |
| MySQL (8.4) | tested in CI | `START TRANSACTION READ ONLY`; the driver refuses writes first | `EXPLAIN` |
| MariaDB (11.4) | tested in CI | `START TRANSACTION READ ONLY`, server refuses writes | `EXPLAIN` |
| SQL Server (2022) | tested in CI | **none exists**: rollback only, the read-only account matters most | `SHOWPLAN_ALL` (no parameters) |
| SQLite | tested in CI | file opened read-only, `PRAGMA query_only` | `EXPLAIN QUERY PLAN` |
| H2 | tested in CI | an embedded file is opened read-only; a server or in-memory database gets rollback only | `EXPLAIN` |
| Oracle, DB2, Snowflake, … | works with its driver, **not tested by us** | `Connection.setReadOnly` where the driver honours it, and rollback | not available |

For engines not tested, the classifier applies the deny lists of every engine, and the privilege check reports
"unknown": `--check-config` warns, and the account is all that stands between the model and a write.

## Limits

| Limit | Default | What happens |
|---|---|---|
| `timeout_seconds` | 30 | the statement is cancelled (JDBC timeout, a watchdog, and the engine's own setting where it has one); `Timeout` |
| `max_rows` | 200 | no more rows are read; `truncatedBy: max_rows` |
| `max_cell_chars` | 1,000 | longer values are cut and marked `…[+N chars]` |
| `max_response_chars` | 60,000 | rows stop before the answer exceeds it; `TooLarge` if not even one row fits |

## Masking

Rules match the source table and column of each result column, not only its alias. Drivers disagree on what they
report, so the parsed select list is trusted over the driver, and doubt resolves to masking: a renamed column, an
expression over a masked column, a subquery or a `UNION` that reads one are masked too. Masks: `redact`, `hash` (an
HMAC with a key drawn at each start, so values can be compared within a session but not looked up), `keep-last-N`.
Over-masking a harmless expression is possible; it is the safer failure. A view that renames a masked column needs its
own rule (`*.email` covers both). Details: [ADR 4](docs/adr/0004-masking-is-best-effort.md).

## Audit log

One JSON object per line, appended and flushed before the answer goes back:

```json
{"time":"2026-12-20T10:15:02Z","client":"claude-code","tool":"run_query","connection":"sales","statement":"SELECT …","parameterCount":1,"outcome":"OK","rowCount":12,"truncated":false,"elapsedMs":38,"detail":null}
```

Refused calls are `REFUSED`, failures `FAILED` with their error type. Parameter values and result data are never
written.

## Building and testing

Java 25 (a toolchain is downloaded if missing). On a shared machine, run Gradle at low priority:

```sh
./gradlew --priority low --max-workers 4 check          # tests, detekt, ktlint, coverage, architecture
./gradlew :app:demoDatabase                             # build/demo/bank-demo.db
./gradlew :app:fatJar                                   # app/build/libs/sql-gateway-mcp-<version>-all.jar
./gradlew :app:jpackageZip                              # the app with its own runtime, for this OS
```

- `check` runs everything that needs no Docker: the domain and use cases with fakes of the ports, the hostile-statement
  table, the contract and defence tests against H2 and SQLite, the MCP adapter driven by hand-written JSON-RPC, and a
  protocol test that starts the server as its own process and talks to it over stdio.
- The contract and defence tests against PostgreSQL, MySQL, MariaDB and SQL Server run with Testcontainers, one CI
  job per engine; with Docker you can run one locally:
  `./gradlew :adapters:jdbc:containerTest -Psqlgateway.engines=postgresql`.
- The **defence test** connects with an account that *can* write and sends writes straight to the JDBC adapter, as if
  they had slipped past the classifier: they must fail, and a checksum of tables, columns and rows must not change. A
  probe also reads the server's own read-only flag from inside the gateway's transaction.

## Architecture

Hexagonal, in Gradle modules, with the dependency rules tested by Konsist:

```text
domain/              pure Kotlin: query policy, masking, limits, results, typed errors
application/         the seven use cases and their ports
adapters/sqlparser   the classifier (JSqlParser)
adapters/jdbc        catalog and executor over JDBC, one dialect per engine
adapters/secrets     env: references
adapters/audit       the JSON Lines audit log
adapters/mcp         the MCP server (official Kotlin SDK)
app/                 configuration, wiring, command line, demo database
architecture-tests/  the dependency rules
```

Design: [docs/DESIGN.md](docs/DESIGN.md). Decisions: [docs/adr/](docs/adr/).

## Roadmap

- **Evaluation**: 20+ questions with known answers on the demo bank, answered by a model with and without the server
  through the `skill-evals` harness, results published as measured. (Next step.)
- `keychain:` secret references (Windows Credential Manager, macOS Keychain, Secret Service), once testable on all
  three in CI.
- A container image; Streamable HTTP with authentication; a connection pool.
- Writes behind explicit per-connection opt-in and per-statement confirmation.
- NoSQL stores as separate adapters with their own tools; saved queries as MCP resources.

## License

MIT, see [LICENSE](LICENSE). The bundled JDBC drivers keep their own licenses (MySQL Connector/J: GPLv2 with the
Universal FOSS Exception).
