# ADR-0002: A pure Rust core: inputs in, state, events and effects out

**Date**: 2026-12-19
**Status**: accepted
**Deciders**: maintainer

## Context

Logic must be shared by Android and iOS, testable without an emulator, and replayable to reproduce bugs from real drives. Navigation logic is time and order sensitive.

## Decision

All product logic lives in a Rust workspace whose single entry point is `step(model, input, now) -> output`. The core does no I/O, reads no clock and spawns no threads. Side effects are returned as data and executed by the platform shell.

## Alternatives Considered

### Kotlin Multiplatform core
- **Pros**: One language with the Android UI
- **Cons**: Weaker on iOS, no sans-IO culture, the maintainer wants Rust
- **Why not**: Rust gives stronger guarantees and a reusable native library

### Rust core with callbacks into the shell (foreign traits)
- **Pros**: Looks simpler at first
- **Cons**: Re-entrancy, threads and hidden ordering; hard to replay
- **Why not**: Effects as data keep the core deterministic

### Crux framework
- **Pros**: Same pattern, ready made
- **Cons**: Pre-1.0, adds its own serialization layer
- **Why not**: We take the pattern and keep UniFFI as the transport

## Consequences

### Positive
- Deterministic replay, snapshot tests, fuzzing
- One FFI surface; shells stay thin

### Negative
- More plumbing: every side effect is an effect type plus a result input
- The team needs Rust skills

### Risks
- Chatty FFI: rule of one call per fix or user action, enforced in review and by a benchmark
