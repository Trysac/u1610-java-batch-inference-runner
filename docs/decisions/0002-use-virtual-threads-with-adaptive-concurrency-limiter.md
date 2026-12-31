# Use virtual threads with adaptive concurrency limiter

Status: accepted (generated, pending human review)

## Context

Batch inference must process many rows concurrently but handle rate limits and transient failures gracefully.

## Decision

Use Java 21 virtual threads via Executors.newVirtualThreadPerTaskExecutor, with an AdaptiveLimiter that decreases concurrency on 429 responses or slowness and increases after consecutive successes.

## Consequences

Low overhead per task, automatic adaptation to server load. Limiter is simple and testable.
