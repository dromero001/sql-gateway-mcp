# 1. Kotlin/JVM and JDBC as the abstraction over databases

Status: accepted · 2026-12-19

## Context

The server must talk to many SQL engines through one set of tools. Each engine has its own driver, metadata catalog,
quoting rules, row-limit syntax and explain command.

## Decision

Kotlin on the JVM, with **JDBC** as the abstraction: every relevant SQL engine ships a JDBC driver, and
`java.sql.DatabaseMetaData` already exposes schemas, tables, columns, keys and indexes in one shape. What JDBC does not
cover goes into a small `Dialect` per engine (identifier quoting, read-only session, explain, privilege check), with a
generic dialect for engines we do not test. Rows are limited with `Statement.setMaxRows` and the fetch size, not by
rewriting the SQL, so no dialect-specific `LIMIT`/`TOP` is needed.

The MCP side uses the official Kotlin SDK; the version is pinned when implementation starts.

## Consequences

- One code path for metadata and execution; dialect differences are isolated and tested per engine.
- Any JDBC driver works by dropping it into `drivers/`; only the tested engines are promised.
- The JVM start-up time (about a second) is acceptable for a stdio server started once per session.
- NoSQL stores do not fit this abstraction and are out of scope (DESIGN, *v1 scope*).
