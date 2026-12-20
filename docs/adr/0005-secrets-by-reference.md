# 5. Secrets by reference, never in the configuration or the conversation

Status: accepted · 2026-12-19

## Context

MCP client configurations are often copied, shared and committed. Anything a tool returns or accepts can end up in a
model provider's logs.

## Decision

The configuration file holds a **reference** to each password (`env:SALES_DB_PASSWORD` or `keychain:sales-db`), never
the value; the server resolves it at connection time. No tool takes a JDBC URL, user or password as input: tools take
a connection **name** from the configuration. Errors and audit records never include credentials, and the JDBC URL is
shown with any password parameter removed.

## Consequences

- The model cannot connect anywhere the user did not configure, which also closes a path to internal hosts.
- The keychain resolver needs per-OS code (Windows Credential Manager, macOS Keychain, Secret Service on Linux); v1
  ships `env:` and adds `keychain:` if it can be tested on all three in CI, otherwise it is documented as a roadmap
  item.

## Note, 2026-12-20: `keychain:` stays on the roadmap

v1 ships the `env:` resolver only. Reading the keychain of each operating system (Windows Credential Manager, macOS
Keychain, Secret Service on Linux) needs native code or a library per OS, and the Linux runner of the CI has no Secret
Service session to test it against, so it could not be tested on all three. A `keychain:` reference is accepted by the
configuration and refused when the connection opens, with an error that points to `env:`.
