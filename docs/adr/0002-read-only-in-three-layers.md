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
