# Changelog

All notable changes to this project are documented here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and versions follow [Semantic Versioning](https://semver.org).

## [Unreleased]

## [1.0.1] - 2026-12-20

### Fixed

- The classifier no longer refuses two valid constructs that JSqlParser 5.4, the latest release, cannot parse, both
  found by the evaluation: SQLite's `GLOB` operator, and a column, alias or table named `sample` (in every engine).
  They are rewritten for the classifier's eyes only, with the parser's own lexer, and judged like any other
  statement; the engine runs the text it was given, and every hostile statement is still refused (ADR 2).
- The release workflow attaches the Linux package and the runnable JAR too; in 1.0.0 they were attached by hand.

### Added

- A measured evaluation in `eval/` (README, Measured): 20 questions with exact answers and 5 safety cases on the demo
  bank plus planted rows, run with the database file and a shell or with the gateway alone, on Claude Haiku and
  Sonnet through the `skill-evals` harness; the eval set, its ground-truth test, the runner and every raw result.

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
