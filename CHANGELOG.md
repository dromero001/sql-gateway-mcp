# Changelog

All notable changes to this project are documented here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and versions follow [Semantic Versioning](https://semver.org).

## [1.0.0] - 2026-12-20

The first release: read-only access to SQL databases for AI assistants, over MCP.

### Added

- Seven read-only MCP tools over stdio: `list_connections`, `list_schemas`, `list_tables`, `describe_table`,
  `sample_rows`, `run_query` and `explain_query`, with compact JSON results and typed errors.
- Read-only enforced in three layers (ADR 2): a SQL classifier over JSqlParser with per-engine deny lists, the engine's
  read-only transaction always rolled back, and a check of the account's privileges at start-up, in
  `list_connections` and in `--check-config`.
- Server-side limits on every call (ADR 3): statement timeout, maximum rows, maximum characters per cell and per
  response, with the limit that cut a result named in it.
- Masking of sensitive columns by configuration (ADR 4): `redact`, `hash` (keyed per run) and `keep-last-N`.
- Secrets by reference (ADR 5): `env:` references; tools take connection names only, and URLs are shown without
  passwords.
- An append-only JSON Lines audit log of every call, with row counts and never the data.
- Engines: PostgreSQL, MySQL, MariaDB, SQL Server, SQLite and H2 bundled and tested in CI; any other JDBC driver from
  a `drivers/` folder with a generic dialect.
- Configuration in one TOML file, checked at start-up with every problem reported at once.
- `--check-config`, `--self-check` and `--create-demo` (an invented demo bank in SQLite).
- Releases: a runnable JAR and a jpackage'd app with its own Java runtime for Windows, macOS and Linux.
