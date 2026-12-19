# ADR-0009: Instructions generated in the core, voices as data

**Date**: 2026-12-19
**Status**: accepted
**Deciders**: maintainer

## Context

Server-generated instruction strings tie language, wording and units to the routing provider. The fork ran JavaScript from voice packs. We want four launch languages, community voices and a less-chatty mode.

## Decision

The routing provider gives typed maneuvers. The core decides when to speak and builds the sentence from message keys with Fluent, per locale and unit. A voice pack is a manifest and a phrase table of audio clips, with TTS as fallback. Packs contain no code.

## Alternatives Considered

### Use the provider's voice instructions
- **Pros**: Zero work per language
- **Cons**: No control of wording, timing or verbosity; no clips
- **Why not**: Voice is a core part of the product

### Scripted voice packs
- **Pros**: Flexible grammar
- **Cons**: Code from strangers running in the app
- **Why not**: Fluent covers grammar without code

## Consequences

### Positive
- Same wording on banner and voice
- New languages are translation files

### Negative
- We own the grammar of every language we ship

### Risks
- Poor translations: native review per language and replay tests that print every prompt
