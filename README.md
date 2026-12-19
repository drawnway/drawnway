# Drawnway

Turn-by-turn navigation that follows the exact route you drew on a map. As simple as Waze, with
no ads, in any country, built on an open Rust navigation core.

**Status: design.** No app code yet. This repository holds the design and the product backlog,
and will hold the code: the Rust core, the Android app, the server and the data tools.

## Start here

| Document | What it covers |
|---|---|
| [Vision](product/VISION.md) | Who it is for, principles, scope by milestone, non-goals |
| [Architecture](product/ARCHITECTURE.md) | Pure Rust core, Kotlin shell, providers, server, testing |
| [Navigation core](product/NAV-CORE.md) | Route model, matcher, off-route policy, instructions, alerts |
| [UX](product/UX.md) | Screens, flows, driving HUD, design tokens, accessibility |
| [Decisions](product/adr/README.md) | Architecture decision records |
| [Backlog](product/BACKLOG.md) | Every story, by milestone and epic |

The backlog is generated. Edit `product/backlog.src`, then run:

```
python3 -I product/build_backlog.py
```

The script checks that IDs are unique, dependencies exist and no story depends on a later
milestone.

## Stack

- **Core:** Rust, no I/O. `step(model, input, now)` returns events and effects. One UniFFI surface.
- **Android:** Kotlin, Jetpack Compose, Material 3. iOS later, on the same core.
- **Map:** MapLibre Native. **Routing:** Valhalla. **Data:** OpenStreetMap.

## History

The first Drawnway app was a hard fork of OsmAnd. It is archived, read-only, at
[drawnway/drawnway-android](https://github.com/drawnway/drawnway-android). None of its code is
used here. [PROJECT.md](PROJECT.md) keeps the plan and audit of that first app.

## License

Planned: Apache-2.0 for the core, apps and data tools, AGPL-3.0 for the server
([ADR-0006](product/adr/0006-licenses.md)). The license files are added with the first code.
Until then the documents in this repository are under [LICENSE](LICENSE).
