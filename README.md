# Drawnway

Turn-by-turn navigation that follows the exact route you drew on a map. No ads, in any country,
built on an open Rust navigation core.

**Status: early development.** The code lands here as it is written: a Rust core, an Android app
(Kotlin, Jetpack Compose), MapLibre for the map and Valhalla for routing.

## Build

The Rust core lives in `core/`. With [rustup](https://rustup.rs) installed:

```
cd core
cargo test
```

See [CONTRIBUTING.md](CONTRIBUTING.md) for the checks CI runs.

## History

The first Drawnway app was a hard fork of OsmAnd. It is archived, read-only, at
[drawnway/drawnway-android](https://github.com/drawnway/drawnway-android). None of its code is
used here. [PROJECT.md](PROJECT.md) keeps the plan and audit of that first app.

## License

Apache-2.0. See [LICENSE](LICENSE).
