# ADR-0005: MapLibre Native for map rendering

**Date**: 2026-12-19
**Status**: accepted
**Deciders**: maintainer

## Context

We need a vector map with our own day and night driving styles, a route line colored by congestion, a camera that follows the puck, and offline packs later.

## Decision

MapLibre Native on Android (and iOS later), wrapped in `platform-map`. Features never touch MapLibre types. Tiles follow the OpenMapTiles schema.

## Alternatives Considered

### Write a renderer in Rust
- **Pros**: One language
- **Cons**: Years of GPU work
- **Why not**: Not our product

### Google Maps or Mapbox SDK
- **Pros**: Polished
- **Cons**: Closed, paid, terms forbid offline and open distribution
- **Why not**: Against the project's principles

## Consequences

### Positive
- Open, widely used, styles are data

### Negative
- Vulkan backend still receiving fixes; the Compose wrapper is pre-1.0

### Risks
- Renderer regressions: pinned version, screenshots on real devices before upgrades
