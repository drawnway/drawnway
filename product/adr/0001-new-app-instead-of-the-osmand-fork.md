# ADR-0001: Build a new app instead of continuing the OsmAnd fork

**Date**: 2026-12-19
**Status**: accepted
**Deciders**: maintainer

## Context

Audits of the fork found that the UI (1070 View layouts under CC-BY-NC-ND), the alert pipeline, the settings, the data layer (110 AsyncTask classes) and the voice format (JavaScript in packs) would all be rebuilt. The routing engine uses precomputed shortcuts and cannot take live traffic. Maps depend on OsmAnd's format and download servers.

## Decision

We build a new product, Drawnway 2. No OsmAnd code, format or server is carried over. The fork stays as the legacy app, with bug fixes only, until milestone M2 replaces it.

## Alternatives Considered

### Keep the fork and add a Compose shell
- **Pros**: Offline maps and routing work today
- **Cons**: Everything else is rebuilt anyway; no live traffic; license constraints on assets
- **Why not**: The remaining value does not justify carrying the code

### Fork another app (Organic Maps, CoMaps)
- **Pros**: Mature offline maps
- **Cons**: Own C++ core and map format, same coupling problem
- **Why not**: We would inherit another engine we cannot shape

## Consequences

### Positive
- Clean licensing and a design made for live traffic and alerts
- One architecture across Android and iOS

### Negative
- Offline maps and routing are lost until M5
- A long road before parity with the fork's features

### Risks
- The new app takes longer than expected: the fork keeps working meanwhile, and M1 is scoped to replace the maintainer's daily use first
