# ADR-0008: Privacy model for location and reports

**Date**: 2026-12-19
**Status**: accepted
**Deciders**: maintainer

## Context

A Waze-like app needs live data from drivers. Location traces are personal data even when pseudonymous. The project promises no tracking and no selling of data.

## Decision

No account is required. Nothing is uploaded by default except what a request needs (routing, tiles). Traffic sharing is opt-in: a random id per trip, start and end trimmed, samples discarded after map matching, and a segment is published only above a minimum number of distinct contributors. Reports carry a per-install key used only for rate limiting and reputation. No third-party analytics or crash SDKs.

## Alternatives Considered

### Accounts required
- **Pros**: Easier abuse control
- **Cons**: Against the product promise
- **Why not**: Reputation without identity is enough at our scale

### Differential privacy
- **Pros**: Formal guarantee
- **Cons**: Poor at low traffic density
- **Why not**: Thresholds on busy roads, silence on sparse ones

## Consequences

### Positive
- Simple to explain in the privacy policy
- Self-hosters inherit the same rules

### Negative
- Abuse control is harder without accounts
- Less data on quiet roads

### Risks
- Re-identification from sparse data: thresholds, trimming and no raw retention; reviewed before M6
