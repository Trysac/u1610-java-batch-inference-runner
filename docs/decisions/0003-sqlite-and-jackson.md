# 3. Use SQLite JDBC and Jackson

- Status: accepted
- Date: 2026

## Context

The runner must record the state of each row so that a killed process loses nothing, and it must read
and write JSON. The JDK has neither an embedded database nor a JSON parser.

## Decision

We depend on `org.xerial:sqlite-jdbc` for the state and on `jackson-databind` for JSON. Both are
packed in the single JAR. HTTP uses the JDK client, and there is no framework.

## Consequences

- Transactions and crash recovery come from SQLite instead of our own file format.
- The JAR carries native libraries of SQLite for the common platforms, which makes it larger.
- Both dependencies need updates when an advisory appears; the gates check them.
