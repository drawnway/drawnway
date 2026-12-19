# ADR-0010: One repository for core, apps, server and data tools

**Date**: 2026-12-19
**Status**: accepted
**Deciders**: maintainer

## Context

Core, Android app, server and data pipeline share types (`dw-api-types`) and change together. The project has one maintainer today.

## Decision

A monorepo, `drawnway/drawnway`: `core/`, `apps/android/`, `apps/ios/` later, `server/`, `data/`, `docs/`. Each area has its own CI job with path filters and its own release line.

## Alternatives Considered

### One repository per component
- **Pros**: Clear ownership, smaller clones
- **Cons**: Cross-cutting changes need several coordinated PRs
- **Why not**: Too much ceremony for the team size

## Consequences

### Positive
- Atomic changes across core and shell
- One issue tracker and one contributor guide

### Negative
- CI needs path filters to stay fast
- Mixed licenses in one tree need clear headers

### Risks
- Repository growth: large fixtures go to Git LFS or a release asset
