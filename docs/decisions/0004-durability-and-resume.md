# 4. Record each row before and after its request

- Status: accepted
- Date: 2026

## Context

A request that left cannot be taken back, and the chat-completions interface has no key that makes a
repeated request free. If the process dies between the request and the record of its answer, nobody
can know from this side whether the server did the work.

## Decision

- A row is recorded as sent before its request leaves, and as done or failed after its answer.
- A row found as sent at the start of a run is sent again and marked. The report lists the marked
  rows as maybe sent twice.
- A finished row is sent again only if its text, the model or the schema changed.
- The token total covers all runs on the state file. The limit is checked after each answer.
- The two final files are written from the state, in the order of the input, when the run ends.

## Consequences

- At most the rows in flight at a kill are paid twice, and the user knows which ones.
- The records are made to survive the death of the process. A power cut may lose the last ones; those
  rows would be sent again.
- The rows in flight when the token limit is reached can go over it.
- After a kill the final files appear only when a later run ends.
