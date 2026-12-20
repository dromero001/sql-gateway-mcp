# 3. Server-side limits on every result

Status: accepted · 2026-12-19

## Context

A model can ask for `SELECT * FROM movements` on a table of fifty million rows: the database works for minutes, the
answer floods the model's context, and the cost lands on the user. Asking the model to add `LIMIT` is not a control.

## Decision

Limits are applied by the server on every call, with per-connection values over global defaults:

- statement timeout (`Statement.setQueryTimeout`, plus the engine's own setting where JDBC's is not enforced);
- maximum rows returned (`setMaxRows`, streaming with a fetch size, never loading more than the cap);
- maximum characters per cell (longer values are cut and marked) and maximum total response size;
- the result always says whether it was truncated and by which limit, so the model knows the answer is partial.

## Consequences

- A truncated result is still useful and honest; the model can refine with `WHERE` or aggregates.
- Limits that are too low make some legitimate questions impossible; they are configurable per connection.

## Note, 2026-12-20: the limits as built

Defaults: 30 seconds, 200 rows, 1,000 characters per cell, 60,000 characters per response. The timeout is enforced
three ways: `Statement.setQueryTimeout`, a watchdog that cancels the statement half a second later (SQLite and some
drivers do not honour the JDBC timeout), and the engine's own setting where it has one (`statement_timeout` in
PostgreSQL, `max_execution_time` in MySQL, `max_statement_time` in MariaDB). Rows are capped with `setMaxRows` at one
more than the limit, so the result can say it was cut. When not even one row fits in the response, the call fails with
`TooLarge` and asks for fewer or shorter columns.
