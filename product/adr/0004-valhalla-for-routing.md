# ADR-0004: Valhalla for routing, map matching and live traffic

**Date**: 2026-12-19
**Status**: accepted
**Deciders**: maintainer

## Context

We need routing with dynamic costs (live traffic), map matching for drawn routes and for crowdsourced speeds, lanes and maneuvers, many languages, and a path to on-device use.

## Decision

Valhalla, self-hosted, behind the `providers::valhalla` adapter module. On-device Valhalla is evaluated in M5.

## Alternatives Considered

### OSRM
- **Pros**: Fast, simple
- **Cons**: Precomputed (CH, MLD): poor with live weights
- **Why not**: Same limitation that ruled out the fork's engine

### GraphHopper
- **Pros**: Custom models, Java
- **Cons**: Weaker traffic story, heavy for mobile
- **Why not**: Valhalla fits traffic and map matching better

### A Rust routing engine
- **Pros**: One language
- **Cons**: None is production ready for turn-by-turn
- **Why not**: Not worth writing

## Consequences

### Positive
- Live traffic through traffic tiles; `trace_route` for drawn routes
- MIT license

### Negative
- We operate tile builds and a server
- Hosted free tiers are non-commercial, so self-hosting starts early

### Risks
- Breaking API changes between versions: pinned version and contract tests
