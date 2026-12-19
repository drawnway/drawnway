# Drawnway 2: architecture

Status: design, 2026-12-19, revised after an architecture review the same day. Decisions are
recorded in `adr/`. The navigation engine has its own document, `NAV-CORE.md`. Screens are in
`UX.md`.

## 1. Shape

Hexagonal, with a pure core. Three rules hold everywhere:

1. **The core does no I/O.** No network, no files, no clock, no threads, no globals. It receives
   inputs and returns events, effects and view models.
2. **Dependencies point inward.** Shells and adapters depend on the core. The core depends on
   nothing platform specific. Vendor types never leave their adapter module.
3. **Shells hold no logic.** A screen renders a view model and sends inputs. The shell never
   queues, retries, prioritizes or times anything on its own.

```mermaid
flowchart LR
  subgraph Shell["Shell (Kotlin now, Swift later)"]
    UI["Compose screens"]
    Map["MapLibre"]
    Loc["Location"]
    Tts["Speech player"]
    Net["HTTP"]
    Store["Storage"]
  end
  subgraph Core["drawnway-core (Rust)"]
    FFI["dw-ffi"]
    App["dw-app: step, model, views, alerts, traffic, reports, settings, providers"]
    Nav["dw-nav"]
    Voice["dw-voice"]
    Route["dw-route"]
    Geo["dw-geo"]
  end
  UI -- inputs --> FFI
  Loc -- fixes --> FFI
  FFI -- "Update: views, events, effects" --> UI & Map
  FFI -- effects --> Net & Tts & Store
  Net & Tts & Store -- results --> FFI
  FFI --> App
  App --> Nav & Voice
  Nav --> Route
  Voice --> Route
  Route --> Geo
```

## 2. The core contract

```rust
/// Pure. Same inputs give the same outputs, on a phone, in a test or in a replay.
pub fn step(model: &mut Model, input: Input, now: Timestamp) -> Output;

pub struct Output {
    pub events: Vec<Event>,    // things that happened, for the shell to react to once
    pub effects: Vec<Effect>,  // work the shell must do and answer with an Input
    pub dirty: ViewSet,        // which view models changed
}
```

- `Input` is everything that can happen: a GPS fix, a user action, an effect result, a prepared
  route, a lifecycle change. It is command-as-data, so a drive can be recorded.
- `Effect` is a request as data: `Http`, `Speak`, `Store`, `Schedule`, `SetLocationMode`,
  `Notify`, `Haptic`, `Cancel`.
- `Event` is one-shot, for things a snapshot cannot express: `ArrivedAtDestination`,
  `ReportSent`, `ImportFailed { reason }`, `CoreRecovered`.
- `now` is passed in. The core never reads a clock.
- View models are plain data built from the model: `HomeView`, `DriveView`, `RoutePreviewView`,
  `ReportSheetView`, `SettingsView`, `OnboardingView`.

Mutation style is one everywhere: functions take `&mut State` and push to an output vector.
Determinism does not need immutability, and it avoids cloning state on every fix.

### 2.1 Effect protocol

1. `EffectId` is a `u64` counter in `Model`. Ids are never reused.
2. Every effect that produces a result carries an id. The shell answers exactly once with
   `Input::EffectResult { id, result }`.
3. `Effect::Cancel(id)` applies to `Http`, `Speak` and `Schedule`. The shell answers
   `Cancelled`, or nothing if the effect had already finished.
4. The model stores each pending request under its purpose (`pending_reroute: Option<EffectId>`).
   A result whose id is not pending is dropped and counted. This makes stale answers harmless.
5. `Http` carries a `timeout`. The shell must answer `Timeout` when it passes.
6. Retries are decided only by the core, through `Schedule` with backoff and jitter from a seeded
   generator in the model. The shell never retries.
7. `Store` effects for the same key run in emission order. The shell uses one serial queue for
   storage.
8. Speech: the core owns the queue. It emits one `Speak { id, utterance, interrupt }` at a time
   and waits for `SpeechDone` or `SpeechFailed`. Priorities and expiry never cross the FFI.

### 2.2 Time and timers

- `Timestamp { mono: Millis, wall: UnixMillis }`. `mono` is the platform's boot-based monotonic
  clock (`SystemClock.elapsedRealtime()` on Android); `wall` is for display only.
- A `Fix` carries its own `mono` time from the location provider. The quality gate compares fix
  times with each other. `now` is used only for deadlines.
- The shell sends no periodic ticks. While a trip, free drive or countdown is active, the core
  keeps exactly one `Schedule { id, after }` armed for its nearest deadline (GPS watchdog, prompt
  trigger, ETA refresh, countdown end) and re-arms it on every step. Its result is `Input::Timer`.

### 2.3 Heavy work off the per-fix path

Parsing a route response, building the spatial index, parsing tiles or a voice pack can take tens
of milliseconds. They must not sit between two fixes. The core exposes pure, lock-free
preparation functions that the shell runs on its IO pool:

```rust
#[uniffi::export]
pub fn prepare_route(bytes: Vec<u8>, format: RouteFormat) -> Result<Arc<PreparedRoute>, CoreError>;
#[uniffi::export]
pub fn prepare_tile(bytes: Vec<u8>, kind: TileKind) -> Result<Arc<PreparedTile>, CoreError>;
```

The result comes back as `Input::RouteReady(..)` or `Input::TileReady(..)`. Replay stays
deterministic: the recording stores the bytes and prepares them again.

Budgets, both benchmarked in CI: 1 ms for `Location` and `Timer` inputs, 5 ms for any other.

## 3. Rust workspace

Crates are added when a second consumer exists, not before. A boundary that buys nothing costs a
public API and a CI rule.

```
core/
  crates/
    dw-geo      primitives and geometry
    dw-route    route model, speed profile, path position, GPX and KML parsers
    dw-nav      navigation engine (the SDK-worthy part)
    dw-voice    announcements to prompts, Fluent bundles, units, voice packs
    dw-app      the application (modules below)
    dw-ffi      the only UniFFI surface, composition root
    dw-sim      simulator, recorder, replay
  tools/
    dw-cli      replay, inspect a route, validate a voice pack
```

Modules inside `dw-app`:

| Module | Owns |
|---|---|
| `app` | `Model`, `Input`, `Effect`, `Event`, `step`, effect bookkeeping, timers |
| `views` | view model builders |
| `trip` | starting, pausing, resuming and ending trips; drives `dw-nav` and `dw-voice` |
| `alerts` | alert model, engine, speed monitor |
| `traffic` | route traffic, faster-route evaluation |
| `reports` | report drafts, offline queue, votes |
| `settings` | typed settings, defaults, migrations |
| `country` | country profiles and country lookup |
| `ports` | `HttpRequest`, `HttpResponse`, `StoreOp`, tile and cache keys |
| `providers::valhalla`, `providers::tomtom`, `providers::photon`, `providers::drawnway` | request builders and response parsers, vendor types private |

Planned splits, each when its second consumer arrives: `dw-api-types` with the server (M3),
`dw-alerts` when the SDK needs it, `dw-provider-*` when a second vendor exists for a capability.

### Dependency rule

```
dw-geo  <-  dw-route  <-  dw-nav
                      <-  dw-voice
dw-app  ->  dw-nav, dw-voice, dw-route, dw-geo
dw-ffi  ->  dw-app
dw-sim  ->  dw-app
```

Inside `dw-app`: `alerts`, `traffic`, `reports`, `settings` and `country` do not import each
other, `providers` or `app`. `providers::*` import only `ports`, `dw-route` and the model types
they produce. `app`, `trip` and `views` wire everything.

A CI check enforces the crate graph over `cargo metadata` and the module rules with a `use`
scan. `dw-geo`, `dw-route` and `dw-nav` may depend on `serde` (derive only), never on
`serde_json`, HTTP types, Fluent or UniFFI. JSON from vendors is parsed only in `providers::*`.

### Public API sketch

| Unit | Public API (sketch) |
|---|---|
| `dw-geo` | `LatLng`, `Meters`, `Seconds`, `Kph`, `Bearing`; `Polyline::project`, `slice`, `point_at`, `bearing_at`; `SegmentIndex::within(p, radius)` |
| `dw-route` | `Route`, `RouteBuilder`, `Maneuver`, `SegmentAttrs`, `SpeedProfile`, `PathPosition`; `DrawnLine::from_gpx(bytes)`, `from_kml(bytes)`; `infer_maneuvers(&Polyline)` |
| `dw-nav` | `Trip::start(route, now)`; `NavEngine::update(&mut Trip, &Fix, now, &mut Vec<NavEvent>)`; `on_timer(..)`; `eta(&Trip, Option<&SpeedProfile>, now)`; `FreeDrive::update(..)` |
| `dw-voice` | `prompt_for(&Announce, &Route, verbosity) -> Option<Prompt>`; `render(&Prompt, &Locale, Option<&VoicePack>) -> Utterance`; `format_distance`, `format_duration` |
| `dw-app::alerts` | `AlertEngine::update(&mut AlertState, &PathPosition, &[Alert], now, &mut Vec<AlertEvent>)`; `SpeedMonitor::update(..)` |
| `dw-app::traffic` | `RouteTraffic`; `speed_profile(&RouteTraffic) -> SpeedProfile`; `evaluate(current, alternatives) -> Option<FasterRoute>` |
| `dw-app::providers::valhalla` | `build_route(q) -> HttpRequest`; `build_trace(chunk) -> HttpRequest`; `parse_route(bytes) -> Result<Vec<RouteBuilder>>` |
| `dw-app` | `step`, `Model::new(config)`, `view_*` |
| `dw-ffi` | `Core::new(config)`, `handle(input, now) -> Update`, `route_geometry(id)`, `prepare_*` |

### Patterns, and where we do not use one

| Problem | Construct | Why |
|---|---|---|
| Mixing meters and seconds, lat and lng | Newtypes in `dw-geo` | Compile-time safety at zero cost |
| App mode | `enum Mode { Idle, Previewing, Driving, FreeDrive, Arrived }` in `dw-app` | Illegal states cannot be built |
| Deviation, reroute policy, alert origin and kind | `enum` with data, matched exhaustively | Closed sets; a trait would be an interface for one caller |
| A vendor API | Adapter module: request builder and response parser, vendor types private | Vendor changes stay in one module |
| User and system actions | `enum Input`, one `match` per reducer | Command as data, recordable |
| Side effects | `enum Effect` returned as data | No callbacks, deterministic |
| Feature on or off | A field in `Settings`, checked by the reducer | No plugin system, no registry |
| Construction with many options | Struct with `Default` and struct update syntax | Builder only if required fields appear |
| Shared immutable data (route, prepared tiles) | `Arc<T>` | One copy, shared with the preparation thread |

Not used: provider traits (adapters are pure functions and tests feed result bytes, so no test
double needs one; a trait arrives with the second vendor), service locators, global singletons
(`LazyLock` only for static tables), an event bus, dependency injection containers, `dyn` where
an `enum` covers it.

### Error model

- Each crate has one `thiserror` enum. Errors keep their source.
- No `unwrap`, `expect`, `panic!` or indexing that can panic outside tests: `clippy::unwrap_used`,
  `expect_used`, `panic`, `indexing_slicing` are denied at workspace level.
- At the FFI, errors become `CoreError { code: ErrorCode, message_key: String, args }`. The shell
  shows `message_key` through the same i18n catalog.
- Parsers treat all input as hostile: size limits, depth limits, no XML entity expansion, numeric
  ranges checked (`LatLng::new` returns `Result`).
- `unsafe_code = "forbid"` in every crate except generated scaffolding in `dw-ffi`.
- The release profile keeps `panic = "unwind"`. If a panic ever poisons the model, `handle`
  rebuilds it from the last `ResumeRecord` and emits `Event::CoreRecovered`, so guidance survives.

## 4. The FFI

One surface, `dw-ffi`, UniFFI proc-macros (no UDL), Kotlin and Swift bindings. `dw-ffi` is the
composition root: it builds the `Model` with its configuration.

```rust
#[derive(uniffi::Object)]
pub struct Core { inner: Mutex<Model> }   // Model: Send, asserted at compile time

#[uniffi::export]
impl Core {
    #[uniffi::constructor]
    pub fn new(config: CoreConfig) -> Result<Arc<Self>, CoreError>;
    /// The single entry point. One call per fix, user action or effect result.
    pub fn handle(&self, input: FfiInput, now: FfiTimestamp) -> Update;
    /// Geometry crosses once per route, never per fix.
    pub fn route_geometry(&self, id: RouteId) -> Result<RouteGeometry, CoreError>;
}

pub struct Update {
    pub events: Vec<Event>,
    pub effects: Vec<Effect>,
    pub drive: Option<DriveView>,      // only the views that changed are filled
    pub home: Option<HomeView>,
    // one optional field per view model
}
```

Rules:
- One crossing and one lock per fix: `handle` returns the changed view models itself.
- `DriveView` carries scalars: snapped position, bearing, `progress` (0 to 1 along the route),
  banner fields, speed, limit, ETA. No geometry.
- `RouteGeometry { coords: Vec<f64>, total_m: f64 }` is flat `lng, lat` pairs. Traffic reaches
  the map as `Vec<(start_fraction, end_fraction, level)>`, which maps onto MapLibre's
  `line-progress` gradient. The shell never decodes polylines or measures distances.
- No async over the FFI. Effects replace it. No foreign traits.

## 5. Threading and the per-fix path

```mermaid
sequenceDiagram
  participant GPS as Location provider
  participant W as Core dispatcher (one thread)
  participant C as Core.handle
  participant UI as Main thread
  participant IO as IO pool
  GPS->>W: fix
  W->>C: Input::Location(fix), now
  C-->>W: Update { events, effects, drive }
  W->>UI: DriveView (StateFlow)
  W->>IO: Http, Store effects
  W->>UI: Speak effect to the player
  IO-->>W: Input::EffectResult
  IO->>IO: prepare_route(bytes)
  IO-->>W: Input::RouteReady
```

- The shell owns one serial dispatcher for the core. Nothing calls `handle` from the main thread.
- `prepare_*` functions do not touch the model and run on the IO pool.
- The map animates the puck between fixes in the shell (interpolation is presentation). The core
  provides snapped position, bearing, speed and match confidence.
- With the screen off, the foreground service keeps the dispatcher alive. Voice and alerts come
  from the same `Update`, so they never depend on a screen being drawn.

## 6. Android shell

```
apps/android/
  app/                 composition root, navigation graph
  core-bridge/         AAR with libdrawnway_core.so, effect runner, StateFlows
  design/              tokens, theme, components
  platform-map/        MapLibre: styles, puck, route line, alert layer
  platform-location/   fused and plain providers, simulated provider for replay
  platform-speech/     plays one utterance: TTS or clips, audio focus, output route
  platform-service/    foreground service, notifications
  platform-auto/       Android Auto (Car App Library)
  feature-onboarding/  feature-home/  feature-search/  feature-routes/
  feature-drive/       feature-report/  feature-settings/
```

- Feature modules depend on `design` and `core-bridge` only. They never see MapLibre, OkHttp or
  each other. A Gradle convention plugin enforces it.
- `core-bridge` holds the effect runner: `Http` on OkHttp, `Store` on DataStore and files through
  one serial queue, `Speak` on `platform-speech`, `Schedule` on the dispatcher's timer.
- Strings: launch-locale Fluent files are embedded in the core with `include_str!`. The core
  returns text already formatted where grammar matters (voice prompts, distances with the
  locale's decimal separator). Static UI labels are Android string resources generated from the
  same Fluent sources, so translators work in one place. Extra locales and voice packs arrive
  later as inputs after a storage read; until one has loaded, English and the default voice apply.
- minSdk 26, targetSdk current, 16 KB page size verified in CI, ABIs arm64-v8a and x86_64.

iOS (M6) mirrors this: a Swift package wrapping the same `dw-ffi`, SwiftUI screens rendering the
same view models.

## 7. Providers and data

| Capability | First provider | Module | Notes |
|---|---|---|---|
| Routing | Valhalla, self-hosted | `providers::valhalla` | Typed maneuvers and lanes; our core builds instructions |
| Map matching of drawn routes | Valhalla `trace_route`, chunked | `providers::valhalla` | Offline fallback: geometric turn inference in `dw-route` |
| Map tiles | OpenMapTiles schema, self-hosted or OpenFreeMap | style JSON in the shell | Day and night styles are ours |
| Search | Photon | `providers::photon` | Self-hosted; offline search in M5 |
| Traffic on a route | TomTom, asked about the route itself | `providers::tomtom` | No conflation needed; key never in the repo |
| Incidents | drawnway-server | `providers::drawnway` | Tile-keyed, polled with ETags |
| Static alerts | Alert tiles built from OSM | `alerts` | Works offline |
| Roads near the car | Road tiles built from OSM (geometry, limit, class, one-way) | `dw-nav` free drive | Speed limit with no route |
| Country rules | Profiles table and country lookup | `country` | Units, driving side, sign style, default limits, camera alert legality |

Every provider module is pure functions: build a request, parse a response. Contract tests run
both against recorded fixtures; a nightly job re-records fixtures against the live service and
opens an issue on drift.

Country rules come from one table. Camera alert defaults follow it: on where allowed, zone-style
where a country restricts exact positions, hidden where warnings are forbidden.

## 8. Server (M3 onward, minimal routing host from M1)

M1 needs only a Valhalla host for the test region. The server proper starts in M3: one Rust
binary (axum, tokio, sqlx), PostgreSQL with PostGIS, object storage.

| Module | Does |
|---|---|
| incidents | Create, vote, expire. Types from the Waze CIFS vocabulary plus confidence and expiry |
| tiles | `GET /v1/incidents/{z}/{x}/{y}` with ETag, cacheable for seconds |
| telemetry | Opt-in trip samples: rotating id per trip, trimmed ends, discarded after matching |
| traffic | Aggregate per segment and time bucket, k-threshold, merge with the provider, write Valhalla live traffic |
| catalog | Voice packs and offline packs index |
| abuse | Rate limits per install key, plausibility checks (reporter near the report, moving) |

API: REST under `/v1`, protobuf bodies with a JSON alternative, OpenAPI published. Wire types
move to a shared `dw-api-types` crate when the server starts. The client never blocks on the
server.

## 9. Storage on device

| Data | Where | Format |
|---|---|---|
| Settings | key-value | versioned, migrated by `settings` |
| Route library | files plus an index | original file kept, prepared route cached |
| Session resume | key-value | `ResumeRecord`, see below |
| Report queue | key-value | pending reports, retried by the core |
| Alert, road and traffic cache | files | tiles with ETag and TTL |
| Voice packs | files | validated on install, never executed |
| Drive recordings (debug, opt-in) | files | header plus `(input, now)` log, trimmed ends |

- The core defines the formats and the operations; the shell only stores bytes.
- A trip is never persisted as its in-memory state. `ResumeRecord { schema, route_ref, along,
  next_waypoint, announced, wall_time }` is stored instead, and the trip is rebuilt through
  `Input::Restore` after the route is read back. Monotonic times do not survive a reboot, so none
  are stored.
- A recording header carries `core_version`, `input_schema`, `CoreConfig` and the settings
  snapshot. Replay refuses a different `input_schema` unless a migration exists.

## 10. Testing

| Level | What | Tooling |
|---|---|---|
| Unit | Geometry, matcher, scheduler, reducers | `cargo test`, `rstest` |
| Property | Projection, slicing, hysteresis invariants, parsers never panic | `proptest` |
| Snapshot | Full event and effect stream of a drive over fixture routes | `insta` |
| Replay | Recorded real drives as regression tests | `dw-sim`, files in `core/fixtures/` |
| Contract | Provider request and response against recorded fixtures | `rstest`, nightly re-record |
| Fuzz | GPX, KML, voice pack manifest, tiles, server payloads | `cargo-fuzz` |
| Benchmark | Per-input time and allocations | `criterion`, budgets enforced |
| FFI | Kotlin calls the real library on the JVM host | JUnit on desktop target |
| UI | View model in, screenshot out | Compose previews, Roborazzi |
| End to end | Simulated drive on an emulator | Maestro, simulated location provider |

Everything above the last two rows runs without an emulator.

## 11. Build, CI and release

- Pinned Rust toolchain (`rust-toolchain.toml`), `cargo fmt`, `clippy` pedantic with the lints of
  section 3 denied, `cargo-deny` (licenses, bans, advisories), `cargo-audit`.
- `cargo-ndk` builds the library; release profile `opt-level = "s"`, LTO, `codegen-units = 1`,
  `strip`, `panic = "unwind"`. A CI step fails if the library grows past its budget or is not
  16 KB aligned.
- Gradle with a version catalog and convention plugins; pinned actions, Conventional Commits,
  release-please, signed commits.
- No analytics or crash SDK. Crash reports are files the user chooses to send.
- Reproducible release builds, so F-Droid can build from source.

## 12. Security and privacy

- Untrusted input: route files, voice packs, tiles, every server response. Parsed in Rust with
  limits.
- Voice packs are data only. Archive extraction rejects absolute paths, `..` and oversized entries.
- API keys come from build config or the user, are stored in Keystore-backed storage, and are
  sent only to their provider.
- Location leaves the device only for: routing requests, tile requests (coarse, by tile), traffic
  for the route, and opt-in telemetry. Each is listed in the privacy policy with a switch where
  one makes sense.
- TLS only, certificate validation by the platform. No WebView.

## 13. What is still unmeasured

These are stories with a measured acceptance check, not assumptions: size of the Rust library,
on-device Valhalla size and speed, MapLibre offline packs and PMTiles support, TomTom terms and
which endpoint evaluates a given route, Valhalla trace limits on the deployed version, Photon
search quality for pt-BR, es and zh, whether Fluent formats numbers per locale.
