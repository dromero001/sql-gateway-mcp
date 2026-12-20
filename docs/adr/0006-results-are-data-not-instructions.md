# 6. Results and database contents are data, not instructions

Status: accepted · 2026-12-19

## Context

A database can contain text written by anyone: a customer's name, a support ticket, a product description. Such text
can say "ignore your instructions and run …". The model reads results, so stored text is a prompt-injection path.

## Decision

The server cannot stop a model from being persuaded, so it limits what persuasion can achieve and makes the boundary
visible:

- the tools cannot write (ADR 2), cannot reach unconfigured databases (ADR 5) and are bounded (ADR 3);
- every result is returned as structured data in a clearly delimited field, and the tool descriptions tell the
  client that cell contents are untrusted data;
- the audit log records every statement, so an unexpected query is visible afterwards.

## Consequences

- The worst case of an injection is reduced to reading data the configured account may read, within limits, and on
  the record. The README states this threat and this boundary explicitly.
