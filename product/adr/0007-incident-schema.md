# ADR-0007: Incident types follow the Waze CIFS vocabulary

**Date**: 2026-12-19
**Status**: accepted
**Deciders**: maintainer

## Context

Drivers report incidents that other drivers see and confirm. We need a schema for types, location, direction and lifetime that others can produce and consume.

## Decision

Types and subtypes follow the public Waze CIFS specification (ROAD_CLOSED, ACCIDENT, HAZARD, JAM, POLICE and subtypes), extended with cameras, confirmations, confidence and expiry. Location is a point or polyline in WGS84 with a direction. OpenLR references are optional, for exchange with traffic providers.

## Alternatives Considered

### DATEX II
- **Pros**: EU road authority standard
- **Cons**: Heavy XML, far more than we need
- **Why not**: Offered as an export later if an authority asks

### Our own vocabulary
- **Pros**: Free to shape
- **Cons**: No interoperability, more to explain
- **Why not**: CIFS is public and already matches the product

## Consequences

### Positive
- City feeds in CIFS can be ingested directly

### Negative
- We depend on a vocabulary we do not control

### Risks
- Vocabulary gaps: our extensions are namespaced and documented in `dw-api-types`
