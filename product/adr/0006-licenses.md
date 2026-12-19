# ADR-0006: Apache-2.0 for core, apps and tools; AGPL-3.0 for the server

**Date**: 2026-12-19
**Status**: accepted
**Deciders**: maintainer

## Context

The fork was GPL-3.0 by inheritance. The new code is ours. We want the core adopted as an SDK, the apps publishable on app stores, and hosted forks of the server to stay open.

## Decision

Core crates, apps and data tools are Apache-2.0. The server is AGPL-3.0. Voice packs in the catalog are CC-BY-SA 4.0 or CC0. Contributions use the Developer Certificate of Origin.

## Alternatives Considered

### GPL-3.0 everywhere
- **Pros**: Strong copyleft
- **Cons**: Friction on the iOS App Store and for SDK adoption
- **Why not**: Limits the reuse we want for the core

### MIT or Apache everywhere
- **Pros**: Simplest
- **Cons**: A closed hosted fork could take the community's data service
- **Why not**: AGPL on the server prevents that

## Consequences

### Positive
- The core can be embedded in other apps
- Server improvements flow back

### Negative
- A company can ship a closed app on our core

### Risks
- Dependency licenses must stay compatible: `cargo-deny` and a Gradle license check in CI
