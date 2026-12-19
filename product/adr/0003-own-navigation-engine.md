# ADR-0003: Write our own navigation engine instead of using Ferrostar

**Date**: 2026-12-19
**Status**: accepted
**Deciders**: maintainer

## Context

Ferrostar (BSD-3, Rust core) covers snapping, step advance, deviation and instruction triggering. Reading its 12k lines showed gaps for our product: no alert or event concept, no traffic model, instructions relayed from the server, snapping only to the current step, state that clones all remaining steps per fix, deviation checked before step advance.

## Decision

We write `dw-nav` and `dw-voice`, plus the alert and traffic modules of `dw-app`, ourselves. Ferrostar is a reference; any code taken from it keeps its license notice.

## Alternatives Considered

### Use Ferrostar as is
- **Pros**: Android Auto template and edge cases solved
- **Cons**: Our differentiators (alerts, traffic, drawn routes, own instructions) live outside it or need a fork
- **Why not**: The navigation engine is the product; depending on a 0.x SDK for it is the wrong place to save effort

### Fork Ferrostar
- **Pros**: Head start
- **Cons**: We would rewrite its state model and carry a divergent fork
- **Why not**: Cheaper to design the model we need

## Consequences

### Positive
- Alerts, traffic and instructions are first class
- Instructions, verbosity and voices are ours in every language

### Negative
- We must solve matching, tunnels and Android Auto ourselves

### Risks
- Matching quality: mitigated by replay fixtures from real drives and a simulator with noise
