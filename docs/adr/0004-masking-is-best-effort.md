# 4. Masking of sensitive columns: useful, and best-effort by nature

Status: accepted · 2026-12-19

## Context

Teams want an assistant to analyse their data without personal data (IBANs, emails, national ids, phone numbers)
travelling to a model provider. The server sees every result, so it can mask values on the way out.

## Decision

Masking rules per connection, matched on the source table and column that `ResultSetMetaData` reports (not only the
alias), with patterns (`*.iban`, `customers.email`) and masks (keep the last 4 characters, hash, or redact). Columns
whose source the driver cannot report (expressions such as `upper(email)` or `email || ''`) are masked when any input
of the statement is a masked column — the classifier knows which columns a statement reads — rather than let through.

## Consequences

- It is honest about its limit: a determined query can still leak information indirectly (counting, comparing,
  `LIKE 'ES91%'`). The README says that masking reduces accidental exposure and that **real protection is a database
  view or a column privilege**, which the server then respects like any other permission.
- Over-masking is possible (a harmless expression over a masked column); it is the safer failure.

## Note, 2026-12-20: what the drivers taught

The contract test checks masking through the whole stack on every engine. Drivers disagree on what they report about
a result column, so the rule was refined:

- SQLite and PostgreSQL report the alias as the column name. The parsed select list is trusted over the driver, and
  for PostgreSQL the base column is read from pgjdbc's own metadata.
- SQL Server's driver reports no table at all (`SELECT *` came back unmasked in the first CI run). When no table is
  reported, the label is matched as a column of every table the statement reads.
- In a set operation (`UNION`…) the driver reports the source of the first query only, so such columns are never
  vouched for: they are masked when the statement reads any masked column.
- Plans (`explain_query`, or `EXPLAIN` through `run_query`) are not masked: they describe the query, not its rows.
- `hash` is an HMAC with a key drawn at random when the server starts: equal values can be compared within a run, and
  a hash cannot be looked up in a dictionary of known emails or IBANs.

A view that renames a masked column is still out of reach unless a rule names the view's column too (`*.email`
covers both); the README says so.

## Note, 2026-12-28: columns read without being named (1.1.0)

A review showed ways around the rules above, each reproduced on a real engine before it was closed:

- `*` hides the names. `WITH x(a, b) AS (SELECT * FROM customers) SELECT b FROM x` reads a masked column that appears
  nowhere in the text. A star counts as reading every column when what is behind it can be reached without its name:
  through a list of names given by position, a set operation, or the row used as one value. Otherwise the column keeps
  its name and is seen where it is used.
- A table's name or alias is its whole row in PostgreSQL: `to_json(c)`, `c::text`, and even `c.to_json`.
- `hash` and `keep-last-N` applied to an expression gave the value away in pieces (`substr(iban, 1, 4)`), or character
  by character with a dictionary of hashed letters. They now apply to the column itself; anything computed from it, or
  whose origin is in doubt, is redacted.
- Errors quote values: `CAST(email AS INTEGER)` answers `invalid input syntax for type integer: "ana@…"`. When a
  statement reads a masked column, the engine's message is withheld unless its SQLSTATE or its fixed beginning says that
  it can only name parts of the statement; the SQLSTATE is always kept.

The price is more masking when a query unites `SELECT *` queries over tables with masked columns. The contract test
runs forty such queries on every engine and looks for pieces of the hidden values in rows and errors alike. What a
query can infer (`WHERE email LIKE 'a%'`) stays out of reach, as said above.
