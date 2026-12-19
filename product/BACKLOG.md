# Drawnway 2: product backlog

Generated from `backlog.src` by `build_backlog.py`. Edit the source, not this file.
Design: `VISION.md`, `ARCHITECTURE.md`, `NAV-CORE.md`, `UX.md`, decisions in `adr/`.

## How to read it

- **Priority:** P0 must have for the milestone; P1 should have; P2 nice to have.
- **Effort:** S up to 2 days; M 3 to 5 days; L 1 to 2 weeks. For one developer who knows the stack. Estimates, not measured.
- **Done when:** the acceptance check. A story without a passing check is not done.
- A story never depends on a story planned in a later milestone (checked by the script).

## Milestones

| Milestone | Goal | Stories | P0 | S | M | L |
|---|---|---|---|---|---|---|
| M0 | Foundations: the stack builds and ships an APK | 24 | 19 | 12 | 12 | 0 |
| M1 | Drawn route: import a route and follow it with voice. Replaces the fork for daily use | 54 | 45 | 23 | 28 | 3 |
| M2 | Driving essentials: search, free navigation, speed and camera alerts, four languages, terms | 72 | 31 | 49 | 22 | 1 |
| M3 | Live: traffic, faster-route prompt, incident reports and confirmations | 39 | 23 | 24 | 15 | 0 |
| M4 | Car and voice: Android Auto, voice packs, share ETA, planned drives | 37 | 0 | 19 | 17 | 1 |
| M5 | Offline: map packs and on-device routing | 4 | 0 | 0 | 0 | 4 |
| M6 | Scale: crowdsourced traffic, iOS, optional accounts | 13 | 1 | 0 | 6 | 7 |
| Total | | 243 | 119 | 127 | 100 | 16 |

## Epics

| Epic | Name | Stories | Milestones |
|---|---|---|---|
| [FND](#fnd-foundations) | Foundations | 14 | M0 to M1 |
| [APP](#app-application-core) | Application core | 8 | M0 to M2 |
| [GEO](#geo-geometry) | Geometry | 5 | M0 to M1 |
| [ROUTE](#route-routes) | Routes | 19 | M0 to M4 |
| [NAV](#nav-navigation-engine) | Navigation engine | 20 | M1 to M4 |
| [ALERT](#alert-alerts) | Alerts | 17 | M2 to M6 |
| [TRAFFIC](#traffic-traffic) | Traffic | 10 | M3 to M6 |
| [REPORT](#report-reporting) | Reporting | 8 | M3 to M4 |
| [SEARCH](#search-search-and-places) | Search and places | 8 | M2 to M5 |
| [VOICE](#voice-voice) | Voice | 12 | M1 to M4 |
| [I18N](#i18n-internationalization) | Internationalization | 10 | M0 to M2 |
| [SET](#set-settings) | Settings | 5 | M1 to M2 |
| [UX](#ux-design-system-and-screens) | Design system and screens | 20 | M0 to M4 |
| [MAP](#map-map) | Map | 11 | M0 to M5 |
| [PLAT](#plat-platform-services) | Platform services | 8 | M1 to M4 |
| [AUTO](#auto-android-auto) | Android Auto | 5 | M4 to M6 |
| [SRV](#srv-server) | Server | 15 | M1 to M6 |
| [DATA](#data-data-pipeline) | Data pipeline | 11 | M1 to M5 |
| [PRIV](#priv-privacy) | Privacy | 5 | M1 to M6 |
| [LEGAL](#legal-terms-and-compliance) | Terms and compliance | 11 | M1 to M3 |
| [QA](#qa-quality-tooling) | Quality tooling | 9 | M1 to M3 |
| [REL](#rel-release) | Release | 8 | M1 to M4 |
| [IOS](#ios-ios) | iOS | 4 | M6 |

## Order of work, by milestone

### M0: Foundations: the stack builds and ships an APK

- **P0:** FND-01, FND-02, FND-03, FND-04, FND-05, FND-06, FND-07, FND-08, APP-01, GEO-01, GEO-02, GEO-03, ROUTE-01, I18N-01, I18N-02, UX-01, UX-02, MAP-01, MAP-05
- **P1:** FND-09, FND-10, FND-11, FND-12, FND-14

### M1: Drawn route: import a route and follow it with voice. Replaces the fork for daily use

- **P0:** APP-02, APP-03, APP-04, APP-05, APP-06, GEO-04, ROUTE-02, ROUTE-03, ROUTE-04, ROUTE-05, ROUTE-06, ROUTE-19, ROUTE-07, NAV-01, NAV-02, NAV-03, NAV-04, NAV-05, NAV-06, NAV-07, NAV-08, VOICE-01, VOICE-02, VOICE-03, I18N-03, SET-01, SET-02, UX-03, UX-04, UX-05, UX-06, MAP-02, MAP-03, MAP-04, PLAT-01, PLAT-02, PLAT-03, SRV-15, DATA-01, PRIV-01, LEGAL-08, QA-01, QA-02, QA-03, REL-01
- **P1:** APP-07, GEO-05, ROUTE-08, NAV-09, NAV-10, MAP-06, QA-04, QA-05
- **P2:** FND-13

### M2: Driving essentials: search, free navigation, speed and camera alerts, four languages, terms

- **P0:** NAV-11, NAV-12, NAV-13, NAV-19, ALERT-01, ALERT-02, ALERT-03, ALERT-04, ALERT-05, ALERT-06, SEARCH-01, SEARCH-02, SEARCH-03, VOICE-04, SET-03, UX-07, UX-08, UX-09, MAP-07, DATA-03, DATA-04, DATA-05, DATA-11, PRIV-02, PRIV-03, LEGAL-01, LEGAL-02, LEGAL-03, LEGAL-04, REL-02, REL-03
- **P1:** APP-08, ROUTE-09, ROUTE-10, ROUTE-11, ROUTE-12, NAV-14, NAV-15, ALERT-07, ALERT-15, ALERT-17, SEARCH-04, SEARCH-05, VOICE-05, I18N-04, I18N-05, I18N-06, I18N-07, I18N-09, I18N-10, SET-04, UX-10, UX-11, UX-18, PLAT-04, PLAT-05, PLAT-06, DATA-02, DATA-10, LEGAL-05, LEGAL-07, LEGAL-09, LEGAL-10, QA-06, QA-07, QA-08, REL-04, REL-05
- **P2:** I18N-08, SET-05, MAP-11, REL-08

### M3: Live: traffic, faster-route prompt, incident reports and confirmations

- **P0:** NAV-16, ALERT-08, ALERT-09, TRAFFIC-01, TRAFFIC-02, TRAFFIC-03, TRAFFIC-04, TRAFFIC-05, REPORT-01, REPORT-02, REPORT-03, REPORT-04, VOICE-12, UX-12, UX-13, MAP-08, SRV-01, SRV-02, SRV-03, SRV-04, SRV-05, SRV-06, LEGAL-06
- **P1:** NAV-20, ALERT-10, ALERT-11, TRAFFIC-06, TRAFFIC-07, REPORT-05, UX-14, MAP-09, SRV-07, SRV-08, DATA-06, PRIV-05, LEGAL-11, REL-06
- **P2:** PLAT-07, QA-09

### M4: Car and voice: Android Auto, voice packs, share ETA, planned drives

- **P1:** VOICE-06, VOICE-07, VOICE-08, AUTO-01, AUTO-02, AUTO-03, AUTO-04
- **P2:** ROUTE-13, ROUTE-14, ROUTE-15, ROUTE-16, ROUTE-17, ROUTE-18, NAV-17, NAV-18, ALERT-12, ALERT-13, ALERT-14, REPORT-06, REPORT-07, REPORT-08, SEARCH-06, SEARCH-08, VOICE-09, VOICE-10, VOICE-11, UX-15, UX-16, UX-17, UX-19, UX-20, PLAT-08, SRV-11, SRV-12, SRV-13, DATA-09, REL-07

### M5: Offline: map packs and on-device routing

- **P1:** SEARCH-07, MAP-10, DATA-07, DATA-08

### M6: Scale: crowdsourced traffic, iOS, optional accounts

- **P0:** PRIV-04
- **P1:** TRAFFIC-08, TRAFFIC-09, SRV-09, SRV-10, IOS-01, IOS-02, IOS-03
- **P2:** ALERT-16, TRAFFIC-10, AUTO-05, SRV-14, IOS-04

## Stories by epic

### FND: Foundations

Repository, toolchains, CI and the bridge between Rust and Kotlin.

| ID | M | P | E | Story | Depends on | Done when |
|---|---|---|---|---|---|---|
| FND-01 | M0 | P0 | S | Monorepo layout (`core/`, `apps/android/`, `server/`, `data/`, `docs/`), licenses per area, DCO, CONTRIBUTING, SECURITY, code of conduct carried from the legacy repo | - | Layout merged; license headers checked in CI |
| FND-02 | M0 | P0 | S | Cargo workspace with pinned toolchain, workspace lints (`unsafe_code` forbid, clippy pedantic, `unwrap_used`, `expect_used`, `panic`, `indexing_slicing` denied), the seven crates of ARCHITECTURE section 3 | FND-01 | `cargo clippy --workspace` passes with the lints on |
| FND-03 | M0 | P0 | S | Dependency direction check over `cargo metadata`, module import rules inside `dw-app`, and `cargo-deny` (licenses, bans, advisories) | FND-02 | A crate depending in the wrong direction fails CI |
| FND-04 | M0 | P0 | M | `dw-ffi` with UniFFI proc-macros: `Core::new`, `handle` returning `Update`, compile-time `Send` check; Kotlin bindings generated in the build | FND-02, APP-01 | A JVM host test calls `handle` on the real library |
| FND-05 | M0 | P0 | M | Android build of the core with `cargo-ndk` (arm64-v8a, x86_64), packaged as the `core-bridge` AAR, release profile for size | FND-04 | APK loads the library on an emulator and a phone |
| FND-06 | M0 | P0 | S | Measure and budget the `.so`: size per ABI, 16 KB page alignment check | FND-05 | CI fails over budget or without 16 KB alignment; numbers recorded |
| FND-07 | M0 | P0 | M | Android project: Gradle version catalog, convention plugins, module graph of ARCHITECTURE section 6, module dependency rule enforced | FND-01 | A feature module importing MapLibre or OkHttp fails the build |
| FND-08 | M0 | P0 | M | CI: Rust (fmt, clippy, test, deny, audit), Android (assemble, unit tests, lint), path filters, caches, pinned actions | FND-02, FND-07 | Both pipelines green under 10 min warm |
| FND-09 | M0 | P1 | S | PR title check, release-please per area, changelog, signed commits rule, CodeRabbit config | FND-08 | A merged PR appears in the right changelog |
| FND-10 | M0 | P1 | M | Effect runner in `core-bridge`: serial core dispatcher, HTTP on OkHttp, storage, timers, `StateFlow` per view model | FND-04, FND-07, APP-01 | An HTTP effect round trip is covered by a test with a fake server |
| FND-11 | M0 | P1 | S | `dw-cli` skeleton (`dw inspect`, `dw replay`) | FND-02 | Runs on macOS and Linux in CI |
| FND-12 | M0 | P1 | S | Developer docs: build on macOS and Linux, architecture tour, how to add a story end to end | FND-05 | A new contributor builds the app from the doc alone |
| FND-13 | M1 | P2 | S | Reproducible release build and F-Droid metadata draft | FND-05 | Two builds from the same commit produce identical APKs |
| FND-14 | M0 | P1 | S | HTTP effect policy: timeouts, retry with backoff and jitter, cancellation | FND-10 | Fake server test covers retry, give up and cancel |

### APP: Application core

The `dw-app` crate that wires engine, voice, effects and views.

| ID | M | P | E | Story | Depends on | Done when |
|---|---|---|---|---|---|---|
| APP-01 | M0 | P0 | M | `dw-app` skeleton: `Model`, `Input`, `Effect`, `Event`, `step`, `EffectId` bookkeeping, stale results dropped | FND-02 | Reducer tests cover an effect round trip and a stale result |
| APP-02 | M1 | P0 | M | Trip reducer: start a library route, feed fixes to `dw-nav`, turn announcements into prompts and `Speak` effects | APP-01, NAV-06, VOICE-01 | Replay of a fixture route emits the expected `Speak` stream |
| APP-03 | M1 | P0 | M | `DriveView` builder and `Update` carrying only changed views; `route_geometry` for the map | APP-02, NAV-07 | One FFI call per fix returns the view; geometry crosses once per route |
| APP-04 | M1 | P0 | S | Speech queue in the core: priorities, expiry, one `Speak` at a time, interrupt rules | APP-02 | An alert interrupts "far", nothing interrupts "now", in snapshots |
| APP-05 | M1 | P0 | S | Timers: one armed `Schedule` for the nearest deadline, no periodic ticks from the shell | APP-01 | GPS watchdog and prompt deadlines fire in replay with no fix |
| APP-06 | M1 | P0 | M | `prepare_route` and `prepare_tile` run off the dispatcher; results enter as inputs | APP-01, ROUTE-01 | Parsing a large route never delays a fix in a stress test |
| APP-07 | M1 | P1 | S | `ResumeRecord` and `Input::Restore`; recording header with core version, input schema, config and settings | APP-02 | Resume after process death; replay refuses a wrong schema |
| APP-08 | M2 | P1 | S | Panic policy: unwind in release, model rebuilt from the last `ResumeRecord`, `CoreRecovered` event | APP-07 | Injected panic in a test build keeps guidance running |

### GEO: Geometry

Primitives every other crate builds on.

| ID | M | P | E | Story | Depends on | Done when |
|---|---|---|---|---|---|---|
| GEO-01 | M0 | P0 | S | Newtypes: `LatLng` (validated), `Meters`, `Seconds`, `Kph`, `Bearing`, `Timestamp` | FND-02 | Invalid coordinates cannot be constructed; unit tests |
| GEO-02 | M0 | P0 | M | `Polyline` with cumulative distances, `project`, `slice`, `point_at`, `bearing_at`, encoded polyline (precision 5 and 6) | GEO-01 | Property tests: projection is within the line, slice lengths add up |
| GEO-03 | M0 | P0 | S | Spatial index over line segments (`rstar`) with radius query | GEO-02 | Query on an 800-point line under 50 microseconds |
| GEO-04 | M1 | P0 | S | Simplification and resampling (Douglas-Peucker, fixed step); densify sparse drawn lines to 10 m | GEO-02 | Error bound respected in property tests |
| GEO-05 | M1 | P1 | S | Tile math (z/x/y, corridor tiles for a line, neighbours) | GEO-01 | Corridor of a test route matches a reference list |

### ROUTE: Routes

Route model, parsers and the drawn-route library.

| ID | M | P | E | Story | Depends on | Done when |
|---|---|---|---|---|---|---|
| ROUTE-01 | M0 | P0 | M | Route model: `Route`, `Maneuver`, `Lane`, `SegmentTable`, `Waypoint`, `RouteSource` | GEO-02 | Model documented; builder used by tests |
| ROUTE-02 | M1 | P0 | M | GPX parser (tracks, routes, waypoints) with size and depth limits | ROUTE-01 | The five test routes parse; fuzzing 10 min without a panic |
| ROUTE-03 | M1 | P0 | M | KML parser (My Maps layers, LineString, Placemark names) | ROUTE-01 | A My Maps export gives one route per layer |
| ROUTE-04 | M1 | P0 | M | Geometric turn inference for a bare line (offline fallback) | ROUTE-01, GEO-04 | Turns on the test routes match a hand-labelled list within one maneuver per 10 |
| ROUTE-05 | M1 | P0 | M | Valhalla adapter: request builders for route and `trace_route`, response parser (maneuvers, lanes, speed limits, speeds, road class, tolls), vendor types private | ROUTE-01, APP-01 | Contract tests over recorded responses |
| ROUTE-06 | M1 | P0 | L | Drawn route matching: densify, match, measure the gap against the local chord, reject stretches, straight connectors, inferred turns on rejected parts | ROUTE-05, ROUTE-04, GEO-04, SRV-15 | Sparse My Maps fixture matches on curves; a wrong parallel road is rejected |
| ROUTE-19 | M1 | P0 | M | Chunked `trace_route` with overlap and stitching, limits read from the deployed server | ROUTE-05, SRV-15 | A 300 km GPX matches end to end |
| ROUTE-07 | M1 | P0 | M | Route library: import, rename, delete, order, thumbnails, original file kept | ROUTE-02, ROUTE-03 | Import from the share sheet lands in the library |
| ROUTE-08 | M1 | P1 | S | Reverse a drawn route and start from the nearest point | ROUTE-07 | Covered by replay tests |
| ROUTE-09 | M2 | P1 | S | Export a route as GPX and share it | ROUTE-07 | Round trip keeps geometry within 1 m |
| ROUTE-10 | M2 | P1 | M | Route options: avoid tolls, ferries, motorways, unpaved; vehicle profile (car, motorcycle) | ROUTE-05 | Options change the request and are shown on the preview |
| ROUTE-11 | M2 | P1 | M | Alternatives: up to three routes with time, distance, tolls | ROUTE-05 | Preview lists alternatives with differences |
| ROUTE-12 | M2 | P1 | S | Waypoints and stops: add, reorder, skip next | ROUTE-05 | A two-stop trip announces each arrival |
| ROUTE-13 | M4 | P2 | M | Import shared links and coordinates (`geo:` URIs, plus codes) | ROUTE-07 | Opening a `geo:` link offers navigation |
| ROUTE-14 | M4 | P2 | M | Draw or edit a route in the app by tapping the map | ROUTE-06 | A route drawn in-app is navigable |
| ROUTE-15 | M4 | P2 | M | Vehicle types beyond car and motorcycle: EV (plug, range) and taxi lanes | ROUTE-10 | Profile changes the route in a fixture |
| ROUTE-16 | M4 | P2 | M | Toll passes and vignettes per country, toll cost estimate on the preview | ROUTE-10 | Estimate shown where the data has prices |
| ROUTE-17 | M4 | P2 | M | Avoid difficult intersections (unprotected turns across traffic) | ROUTE-10 | Option changes the route in a fixture |
| ROUTE-18 | M4 | P2 | S | HOV and carpool lanes: setting and banner hint | ROUTE-05 | HOV lane used only when the setting is on |

### NAV: Navigation engine

The engine described in NAV-CORE.md.

| ID | M | P | E | Story | Depends on | Done when |
|---|---|---|---|---|---|---|
| NAV-01 | M1 | P0 | M | `NavState`, `Trip`, `Cursor` and the `update` and `tick` functions | ROUTE-01 | State machine tests for every transition |
| NAV-02 | M1 | P0 | L | Matcher: candidates over the whole line, scoring by distance, heading and continuity, symmetric continuity guard, start anywhere | NAV-01, GEO-03 | Fixtures pass: mid-route start within 3 fixes, loop, out-and-back, figure eight, parallel carriageways |
| NAV-03 | M1 | P0 | S | Fix quality gate with reference reset after two rejections, alpha-beta smoothing | NAV-02 | Outlier fixes in fixtures are rejected |
| NAV-04 | M1 | P0 | M | Deviation with hysteresis and the threshold table; wrong-way detection | NAV-02 | Zero flapping in a 1 hour noisy simulation |
| NAV-05 | M1 | P0 | M | Drawn-route policy: never reroute, `RejoinHint`, optional path back to the line shown as guidance | NAV-04 | Zero reroutes across all drawn fixtures |
| NAV-06 | M1 | P0 | M | Announcement scheduler: far, prepare, now, then as typed events; predicted crossing time through `next_deadline`; speech length accounted for; no repeats | NAV-01 | Speech for "now" ends 2 to 5 s before the maneuver at 30, 60 and 120 km/h |
| NAV-07 | M1 | P0 | S | Banner state: next maneuver, distance, lanes, next-next | NAV-06 | Banner and voice never disagree in snapshots |
| NAV-08 | M1 | P0 | S | Arrival (end reached, half the route traveled, waypoints in order), waypoint advance, trip summary | NAV-01 | Arrival fires once within 30 m; a loop route does not arrive at its start |
| NAV-09 | M1 | P1 | M | Dead reckoning with speed decay; no "now" while confidence is low; provisional announcements; cursor reset on the first good fix | NAV-03 | After a 40 s tunnel with a jam, no "now" was spoken for a maneuver not reached |
| NAV-10 | M1 | P1 | S | Pause, resume and session restore after process death through `ResumeRecord` | NAV-01, APP-07 | Killing the app mid-drive resumes in the same place |
| NAV-11 | M2 | P0 | M | Reroute policy for calculated routes: automatic with rate limit, ask, never | NAV-04, ROUTE-05 | A simulated wrong turn gets one reroute within 10 s |
| NAV-12 | M2 | P0 | S | ETA from segment speeds with smoothing | NAV-01 | Displayed minute changes at most once per 30 s without new data |
| NAV-13 | M2 | P0 | S | Free drive mode: matcher over road tiles, position on the road, current limit, alerts ahead | NAV-02, DATA-11 | Alerts work with no destination |
| NAV-14 | M2 | P1 | S | Verbosity levels: full, less, alerts only, mute | NAV-06 | Each level covered by a snapshot |
| NAV-15 | M2 | P1 | S | Core benchmarks and budgets: 1 ms per fix and timer, 5 ms for other inputs, under 20 allocations per fix | NAV-02, NAV-06 | CI fails over budget |
| NAV-16 | M3 | P0 | M | Faster-route handling: prompt, swap the route keeping matcher state (evaluation lives in traffic) | NAV-11, TRAFFIC-03 | A fake jam triggers one prompt; declining mutes it for 5 min |
| NAV-17 | M4 | P2 | S | "Repeat last instruction" and "what's next" actions | NAV-06 | Available by button and Android Auto |
| NAV-18 | M4 | P2 | M | Motorway exits and junction views data (exit numbers, toward signs) on the banner | ROUTE-05 | Exit number shown where the data has it |
| NAV-19 | M2 | P0 | S | Roundabouts: exit number on the banner and in voice | NAV-06, ROUTE-05 | Roundabout fixture announces the right exit in four languages |
| NAV-20 | M3 | P1 | S | Reroute around a reported closure on a calculated route; warn only on a drawn route | NAV-11, ALERT-08 | A closure on the route triggers one reroute, none on a drawn route |

### ALERT: Alerts

One pipeline for cameras, limits, hazards and incidents.

| ID | M | P | E | Story | Depends on | Done when |
|---|---|---|---|---|---|---|
| ALERT-01 | M2 | P0 | M | Alert model with `AlertOrigin` and `AlertKind` enums; engine takes a candidate slice and a `PathPosition`; lifecycle per alert | ROUTE-01 | Lifecycle tests for ahead, approaching, at, passed |
| ALERT-02 | M2 | P0 | M | Placement on the route and on the road-ahead cone; direction filtering | ALERT-01, NAV-13 | Opposite-direction alerts are dropped in fixtures |
| ALERT-03 | M2 | P0 | S | Merge, ranking and limits (two on the HUD, one spoken at a time) | ALERT-02 | Snapshot of a dense stretch |
| ALERT-04 | M2 | P0 | M | Speed monitor: limit from route or road, tolerance in % or km/h, hysteresis, works with the screen off | ALERT-01, DATA-04, NAV-13 | One warning per episode in simulation; instrumented test with the screen off |
| ALERT-05 | M2 | P0 | M | Static alert source reading alert tiles (cameras, bumps, rail crossings, school zones) | ALERT-01, DATA-03, GEO-05 | Camera on a test route is announced before it |
| ALERT-06 | M2 | P0 | S | One global switch and one sound switch per alert kind, on by default; camera kinds follow the country profile (allowed, zone only, forbidden) | ALERT-01, SET-01, DATA-05 | Turning a kind off removes chip and voice |
| ALERT-07 | M2 | P1 | S | Estimated speed limits from per-country defaults, marked as estimated | ALERT-04, DATA-04 | Unsigned street shows an estimated limit, never a speeding voice by default |
| ALERT-08 | M3 | P0 | M | Community incident source (server tiles), cache with ETag and TTL, offline tolerant | ALERT-01, SRV-03 | Incident created on the server shows on a replay within one poll |
| ALERT-09 | M3 | P0 | S | "Still there?" confirmation prompt with auto-dismiss and vote | ALERT-08, REPORT-04 | One prompt per 2 min at most; vote reaches the server |
| ALERT-10 | M3 | P1 | S | Traffic jam ahead as an alert | ALERT-01, TRAFFIC-02 | A jam on the route gives one prompt with delay |
| ALERT-11 | M3 | P1 | S | Provider incidents (TomTom) as a source, merged with community reports | ALERT-08, TRAFFIC-01 | Duplicate crash from two sources shows once |
| ALERT-12 | M4 | P2 | S | Average speed zones: entry, running average, exit | ALERT-05 | Average shown through a tagged zone |
| ALERT-13 | M4 | P2 | S | Time-conditional limits and school zone hours | ALERT-04 | Limit changes at the tagged time in tests |
| ALERT-14 | M4 | P2 | S | Alerts near the route, not only on it, within a radius | ALERT-02 | Off-route camera within 100 m is announced |
| ALERT-15 | M2 | P1 | S | Red light cameras and average speed zone entries as static alert kinds | ALERT-05 | Tagged test ways produce each kind |
| ALERT-16 | M6 | P2 | M | Crash-prone zones from open data where the license allows, with a switch | ALERT-05 | One region shipped with its source credited |
| ALERT-17 | M2 | P1 | S | Time cap for alert matching per fix | ALERT-02, NAV-15 | Dense fixture stays under the per-fix budget |

### TRAFFIC: Traffic

Live traffic from a provider, then from our own drivers.

| ID | M | P | E | Story | Depends on | Done when |
|---|---|---|---|---|---|---|
| TRAFFIC-01 | M3 | P0 | M | TomTom adapter: traffic for a given route (sections of congestion and delay along it), endpoint choice verified, recorded contract tests | ROUTE-05 | Sections of a fixture route parse into distance ranges |
| TRAFFIC-02 | M3 | P0 | M | `RouteTraffic`: congestion and speed per distance range, TTL, `speed_profile` for the ETA, fractions for the map gradient | TRAFFIC-01 | Route strip matches a fixture |
| TRAFFIC-03 | M3 | P0 | S | Traffic in the ETA; `evaluate` for alternatives with the saving and cool-down thresholds | TRAFFIC-02, NAV-12 | ETA moves with a fake snapshot |
| TRAFFIC-04 | M3 | P0 | S | Request budget: corridor only, while navigating, cached with TTL, daily quota guard | TRAFFIC-01 | Requests per hour of driving measured and under the plan |
| TRAFFIC-05 | M3 | P0 | S | Verify TomTom terms on caching, display and attribution before release | TRAFFIC-01 | Terms recorded; attribution shown as required |
| TRAFFIC-06 | M3 | P1 | S | Key handling: build config for official builds, user-provided key in settings, never in the repo | TRAFFIC-01 | Secret scan clean; app works with a user key |
| TRAFFIC-07 | M3 | P1 | M | Traffic-aware routing: server-side Valhalla with live traffic tiles fed from the provider | SRV-08, TRAFFIC-01 | A route avoids a jam present in the feed |
| TRAFFIC-08 | M6 | P1 | L | Crowdsourced speeds: client sampling with trip id rotation and trimmed ends, opt-in | PRIV-04, SRV-09 | No sample leaves the phone without opt-in; trimmed ends verified |
| TRAFFIC-09 | M6 | P1 | L | Merge own speeds with the provider feed, weight by confidence | TRAFFIC-08, SRV-10 | Blended speed within tolerance on a test corridor |
| TRAFFIC-10 | M6 | P2 | M | Second provider (HERE) to prove the port | TRAFFIC-01 | Contract test passes with no core change |

### REPORT: Reporting

Drivers report what they see, in two taps.

| ID | M | P | E | Story | Depends on | Done when |
|---|---|---|---|---|---|---|
| REPORT-01 | M3 | P0 | M | Report model with CIFS-derived types and subtypes, position and heading captured at tap | SRV-01 | Draft serializes to the wire type |
| REPORT-02 | M3 | P0 | M | Report sheet flow in the core: category, optional subtype, auto-send countdown, undo | REPORT-01 | Report in 2 taps in a UI test |
| REPORT-03 | M3 | P0 | S | Offline queue with retry and expiry | REPORT-01 | A report made offline is sent on reconnect, or dropped after 10 min |
| REPORT-04 | M3 | P0 | S | Votes: still there, not there | REPORT-01 | Vote changes the incident's confidence on the server |
| REPORT-05 | M3 | P1 | S | Client rate limit and plausibility (moving, one report per minute) | REPORT-02 | Spamming the button sends one report |
| REPORT-06 | M4 | P2 | M | Voice reporting on device ("report a crash") | REPORT-02 | Works offline in the four languages or is hidden |
| REPORT-07 | M4 | P2 | S | Map problem report that opens an OpenStreetMap note | REPORT-02 | Note created with position and text |
| REPORT-08 | M4 | P2 | S | Thank the reporter: anonymous thanks counter, no points | REPORT-04 | A thanked report shows the count to its author |

### SEARCH: Search and places

Finding where to go.

| ID | M | P | E | Story | Depends on | Done when |
|---|---|---|---|---|---|---|
| SEARCH-01 | M2 | P0 | M | `GeocodingProvider` port and Photon adapter (forward, reverse, autocomplete, bias to position) | FND-10 | Contract tests; quality check for pt-BR, es, zh queries recorded |
| SEARCH-02 | M2 | P0 | M | Search flow in the core: debounce, recents, results ranking by distance | SEARCH-01 | Navigation starts in 3 taps from home |
| SEARCH-03 | M2 | P0 | S | Home and work, favorites, recents | SEARCH-02 | One tap from home to a favorite |
| SEARCH-04 | M2 | P1 | S | Coordinates, plus codes and address formats per country | SEARCH-02 | Pasted coordinates resolve |
| SEARCH-05 | M2 | P1 | S | Categories along the route (fuel, charging, parking, food) | SEARCH-01 | Fuel stations ahead listed with detour |
| SEARCH-06 | M4 | P2 | M | Voice destination entry on device | SEARCH-02 | Works in the four languages or is hidden |
| SEARCH-07 | M5 | P1 | L | Offline search from downloaded packs | DATA-08 | Address found with no network |
| SEARCH-08 | M4 | P2 | S | Parking near the destination offered before arrival | SEARCH-05 | Parking list shown within 500 m of the destination |

### VOICE: Voice

Spoken guidance and community voices.

| ID | M | P | E | Story | Depends on | Done when |
|---|---|---|---|---|---|---|
| VOICE-01 | M1 | P0 | M | Prompt catalog: keys and arguments for navigation, with rounding rules for spoken distances | I18N-01 | Every prompt printed in a snapshot per locale |
| VOICE-02 | M1 | P0 | M | `platform-speech`: plays one utterance (TTS engine per locale or clips), reports done or failed, audio focus and ducking, Bluetooth routes | FND-10, APP-04 | Prompt plays over music and restores it |
| VOICE-03 | M1 | P0 | S | Missing or mismatched TTS voice handling with a clear message and a link to install one | VOICE-02 | Chinese selected with no Chinese voice shows the message |
| VOICE-04 | M2 | P0 | S | Alert prompts for every alert kind in the four languages | VOICE-01, ALERT-01 | Snapshot per kind and locale |
| VOICE-05 | M2 | P1 | S | Voice settings in one place: voice, volume, verbosity, mute, output route | VOICE-02, SET-03 | One screen covers them |
| VOICE-06 | M4 | P1 | M | Voice pack format: manifest, phrase table, clips; validation and safe extraction | VOICE-01 | Fuzzed packs never crash; a pack with no code plays every prompt |
| VOICE-07 | M4 | P1 | S | Install a voice pack from a file, with preview | VOICE-06 | Invalid pack rejected with a reason |
| VOICE-08 | M4 | P1 | M | In-app recorder: guided phrase list, record, replay, export a pack | VOICE-06 | A user records and uses a voice without a computer |
| VOICE-09 | M4 | P2 | M | Community voice catalog in the app | VOICE-06, SRV-12 | Install in one tap |
| VOICE-10 | M4 | P2 | S | Street names spoken only when the voice language matches | VOICE-01 | Mismatch drops the name from speech, keeps it on the banner |
| VOICE-11 | M4 | P2 | S | Checks for submitted voice packs: schema, coverage, loudness | VOICE-06 | CI rejects an incomplete pack |
| VOICE-12 | M3 | P0 | S | Prompts for traffic, faster route and incidents in four languages | VOICE-01, NAV-16 | Snapshot per prompt and locale |

### I18N: Internationalization

Four launch languages and a path for the community.

| ID | M | P | E | Story | Depends on | Done when |
|---|---|---|---|---|---|---|
| I18N-01 | M0 | P0 | M | Fluent bundles in `dw-voice` embedded at compile time, locale negotiation, plural rules, locale number formats, fallbacks | FND-02 | Missing key falls back to English and fails a test |
| I18N-02 | M0 | P0 | S | Launch locales: en, pt-BR, es, zh-CN; source of truth in `.ftl`, Android string resources generated | I18N-01 | Build fails when a launch locale misses a key |
| I18N-03 | M1 | P0 | S | Units and formats: metric and imperial, distance, speed, duration, 12 and 24 hour, from locale with an override | I18N-01 | Format tests for the four locales and en-US |
| I18N-04 | M2 | P1 | S | In-app language picker and per-app language support | I18N-02 | Language changes without changing the system |
| I18N-05 | M2 | P1 | S | Pseudo-locales (long text, RTL) in debug; screens use start and end | I18N-02, UX-02 | Every screen checked in both |
| I18N-06 | M2 | P1 | S | CJK typography check: fonts, line breaking, no Latin-sized fields | UX-02 | Screens reviewed in zh-CN on a small phone |
| I18N-07 | M2 | P1 | M | Weblate project wired to the repository, translator guide | I18N-02 | A new language arrives as a PR with no code change |
| I18N-08 | M2 | P2 | S | Translation coverage badge and report | I18N-07 | Badge on the README |
| I18N-09 | M2 | P1 | S | Native review of the four launch languages, including every voice prompt | VOICE-04 | Review notes resolved |
| I18N-10 | M2 | P1 | S | Lint for hardcoded text in the shell and a translator note on every message | I18N-02 | Build fails on hardcoded text or a missing note |

### SET: Settings

One typed settings model, one switch per feature.

| ID | M | P | E | Story | Depends on | Done when |
|---|---|---|---|---|---|---|
| SET-01 | M1 | P0 | M | Settings module: typed schema, defaults, versioning and migrations; units from the locale (country profiles arrive in DATA-05) | FND-02 | Old settings files migrate in tests |
| SET-02 | M1 | P0 | S | Settings persistence through the storage effect | SET-01, FND-10 | Settings survive a restart |
| SET-03 | M2 | P0 | M | Settings view models and screens: about eight top-level items, the rest under Advanced | SET-01, UX-03 | Common choices reachable in two taps |
| SET-04 | M2 | P1 | S | Export and import settings and routes (backup file) | SET-01, ROUTE-07 | Restore on a clean install |
| SET-05 | M2 | P2 | S | Debug menu: simulate a drive, show matcher internals, record a drive | QA-02 | Hidden behind a developer toggle |

### UX: Design system and screens

See UX.md.

| ID | M | P | E | Story | Depends on | Done when |
|---|---|---|---|---|---|---|
| UX-01 | M0 | P0 | M | Design tokens in `design`: color roles light and dark, type scale, spacing, shape, motion; contrast verified | FND-07 | Token previews in both themes; contrast table in the repo |
| UX-02 | M0 | P0 | M | Core components: buttons, CountdownButton, list rows, switches, sheets, banners, with 48 dp and 56 dp driving targets | UX-01 | Screenshot tests per component and state |
| UX-03 | M1 | P0 | M | App shell: edge to edge, predictive back, navigation graph, splash screen | UX-02 | Works on API 26 to current |
| UX-04 | M1 | P0 | L | Drive HUD: turn banner, lane row, speed badge, ETA bar, mute, recenter, off-route banner; portrait and landscape | UX-02, NAV-07, MAP-02, APP-03 | HUD checklist of UX.md passes |
| UX-05 | M1 | P0 | M | Home: map, search entry, route library entry, recents | UX-03 | Start a saved route in 2 taps |
| UX-06 | M1 | P0 | M | Route library and import screens, route preview | ROUTE-07, UX-03 | Import from share sheet to preview in one flow |
| UX-07 | M2 | P0 | M | Onboarding: language, safety and terms, permissions, at most three screens | LEGAL-01, UX-03 | First run under 30 s in a usability run |
| UX-08 | M2 | P0 | M | Search screen and results | SEARCH-02 | 3 taps to navigate |
| UX-09 | M2 | P0 | M | Alert chips and cards, speed limit sign variants (Vienna, MUTCD) by country, over-limit state | ALERT-03, UX-04 | Sign variant follows the country of the route |
| UX-10 | M2 | P1 | S | Day and night themes with automatic switch (sun position, tunnel) | UX-01, MAP-03 | Switch tested at simulated dusk |
| UX-11 | M2 | P1 | M | Accessibility pass: TalkBack, font scale 200%, contrast, touch targets | UX-04 | Checklist passes on every screen |
| UX-12 | M3 | P0 | M | Report sheet and confirmation card | REPORT-02, UX-04 | Report in 2 taps; confirm in 1 |
| UX-13 | M3 | P0 | S | Traffic strip on the ETA bar and faster-route prompt | TRAFFIC-02, NAV-16 | Prompt auto-resolves after the countdown |
| UX-14 | M3 | P1 | M | Adaptive layouts: tablets, foldables, landscape, split screen | UX-04 | Window size classes covered by screenshots |
| UX-15 | M4 | P2 | S | Arrival screen with trip summary and "save this route" | NAV-08 | Shown once at arrival |
| UX-16 | M4 | P2 | M | Share ETA and live trip link | SRV-13 | A recipient sees the ETA update |
| UX-17 | M4 | P2 | M | Planned drives with leave-by reminder | SEARCH-03, TRAFFIC-03 | Reminder fires with a traffic-based time |
| UX-18 | M2 | P1 | S | Usability test protocol and one round with five drivers (parked, then passenger seat) | UX-04 | Findings filed as stories |
| UX-19 | M4 | P2 | S | Calendar events with a place offered as planned drives, on device, opt-in | UX-17 | Event appears only after the user turns it on |
| UX-20 | M4 | P2 | S | Trip history on device, cleared from the privacy screen | NAV-08, PRIV-02 | History lists past trips and clears in one tap |

### MAP: Map

MapLibre behind `platform-map`.

| ID | M | P | E | Story | Depends on | Done when |
|---|---|---|---|---|---|---|
| MAP-01 | M0 | P0 | M | `platform-map` module: MapLibre view in Compose, lifecycle, style loading, attribution | FND-07 | Map renders on the home screen |
| MAP-02 | M1 | P0 | M | Driving camera: follow puck with pitch and zoom by speed, heading up and north up, recenter | MAP-01 | Camera checklist; 60 fps on a mid-range phone |
| MAP-03 | M1 | P0 | M | Day and night driving styles of our own (OpenMapTiles schema), with road hierarchy tuned for driving | MAP-01, UX-01 | Styles reviewed at five zoom levels |
| MAP-04 | M1 | P0 | S | Route line, traveled part, drawn-route original line, waypoint markers | MAP-01 | Line updates within one frame of a new view model |
| MAP-05 | M0 | P0 | S | Tile source decision and hosting (self-hosted or OpenFreeMap) with terms verified | MAP-01 | Decision recorded with costs and terms |
| MAP-06 | M1 | P1 | S | Puck interpolation between fixes | MAP-02 | No visible jumps at 1 Hz |
| MAP-07 | M2 | P0 | S | Alert icons layer with clustering rules | MAP-01, ALERT-03 | Icons match the HUD chips |
| MAP-08 | M3 | P0 | S | Congestion gradient on the route line | MAP-04, TRAFFIC-02 | Colors match the strip |
| MAP-09 | M3 | P1 | S | Traffic layer off the route (optional switch) | MAP-08 | Toggle in map settings |
| MAP-10 | M5 | P1 | L | Offline map packs: download, update, delete, storage accounting | DATA-07 | A region renders in airplane mode |
| MAP-11 | M2 | P2 | S | 3D buildings and landmarks switch, off by default while driving at speed | MAP-03 | No frame drops with it on |

### PLAT: Platform services

Location, background and device integration on Android.

| ID | M | P | E | Story | Depends on | Done when |
|---|---|---|---|---|---|---|
| PLAT-01 | M1 | P0 | M | Location providers (fused when available, platform otherwise), 1 Hz while navigating, lower when idle; simulated provider | FND-10 | Battery and rate measured over a 30 min drive |
| PLAT-02 | M1 | P0 | M | Foreground service for navigation with a turn-by-turn notification | PLAT-01 | Guidance continues with the screen off for 30 min |
| PLAT-03 | M1 | P0 | S | Permission flows with prominent disclosure before the system prompt (final wording in LEGAL-05) | UX-03 | Denying a permission degrades gracefully |
| PLAT-04 | M2 | P1 | S | Keep screen on, proximity and lock screen behavior, picture in picture | PLAT-02 | PiP shows the banner |
| PLAT-05 | M2 | P1 | S | Open from other apps: `geo:` links, shared text, GPX and KML files | ROUTE-07 | Share from a file manager imports the route |
| PLAT-06 | M2 | P1 | S | Battery saver mode: lower map frame rate, dark map | PLAT-01 | Measured saving recorded |
| PLAT-07 | M3 | P2 | S | Heads-up alert notification when the app is in the background | PLAT-02, ALERT-03 | Incident notification appears in the background |
| PLAT-08 | M4 | P2 | S | Media controls on the drive HUD (play, pause, next) for the active player | UX-04 | Controls drive a test media session |

### AUTO: Android Auto

The car screen.

| ID | M | P | E | Story | Depends on | Done when |
|---|---|---|---|---|---|---|
| AUTO-01 | M4 | P1 | L | Car App Library navigation app: map surface, turn banner, ETA, alerts | UX-04, PLAT-02 | Runs on the desktop head unit |
| AUTO-02 | M4 | P1 | M | Destination and route library on the car screen | AUTO-01, SEARCH-03 | Start a saved route from the car |
| AUTO-03 | M4 | P1 | S | Reporting on the car screen with the reduced category set | AUTO-01, REPORT-02 | Two taps on the car screen |
| AUTO-04 | M4 | P1 | S | Car app quality checklist and Play review requirements | AUTO-01 | Checklist passes |
| AUTO-05 | M6 | P2 | L | Android Automotive OS build | AUTO-01 | Decision recorded after M4 |

### SRV: Server

drawnway-server.

| ID | M | P | E | Story | Depends on | Done when |
|---|---|---|---|---|---|---|
| SRV-01 | M3 | P0 | M | `dw-api-types` crate split out of `dw-app`: wire types for incidents, votes, tiles; protobuf and JSON; OpenAPI | FND-02 | Client and server build from the same types |
| SRV-02 | M3 | P0 | M | Server skeleton: axum, configuration, PostgreSQL with PostGIS, migrations, health, structured logs, OpenTelemetry | SRV-01 | Runs locally with one command |
| SRV-03 | M3 | P0 | M | Incidents API: create, vote, expire; tile endpoint with ETag | SRV-02 | Load test: 200 requests per second on a small VPS |
| SRV-04 | M3 | P0 | S | Confidence and lifetime rules per incident type | SRV-03 | Unconfirmed report expires on schedule in tests |
| SRV-05 | M3 | P0 | M | Abuse controls: per-install key, rate limits, plausibility, shadow weighting of new installs | SRV-03 | A burst from one key is throttled |
| SRV-06 | M3 | P0 | S | Deployment: container, one small host, backups, TLS, runbook | SRV-02 | Restore from backup rehearsed |
| SRV-07 | M3 | P1 | S | Notice and action endpoint and moderation log (EU Digital Services Act) | SRV-03, LEGAL-06 | A flagged incident can be removed with a recorded reason |
| SRV-08 | M3 | P1 | M | Valhalla hosting: tile builds, routing endpoint, live traffic tiles | DATA-01, SRV-15 | Routing latency p95 under 500 ms for the test region |
| SRV-09 | M6 | P1 | L | Telemetry ingest with trip-scoped ids, map matching, no raw retention | SRV-02, PRIV-04 | Raw samples gone after matching, verified by test |
| SRV-10 | M6 | P1 | L | Traffic aggregation: segment and time buckets, contributor threshold, merge with the provider | SRV-09 | Segment below the threshold is never published |
| SRV-11 | M4 | P2 | S | Self-hosting guide and a compose file | SRV-06 | A third party runs it from the guide |
| SRV-12 | M4 | P2 | M | Voice and offline pack catalog | SRV-02 | Client lists and downloads a pack |
| SRV-13 | M4 | P2 | M | Share ETA service with expiring links | SRV-02 | Link stops working at arrival plus 30 min |
| SRV-14 | M6 | P2 | M | Optional accounts (sync favorites and routes across devices), end-to-end encrypted | SRV-02 | Server cannot read synced routes |
| SRV-15 | M1 | P0 | M | Minimal Valhalla host for the test region: route and `trace_route`, TLS, trace limits recorded | DATA-01 | The app matches and routes against it from a phone |

### DATA: Data pipeline

From OpenStreetMap to what the app and server load.

| ID | M | P | E | Story | Depends on | Done when |
|---|---|---|---|---|---|---|
| DATA-01 | M1 | P0 | M | Valhalla tile build for the test region, scripted and reproducible | FND-01 | One command builds tiles from an extract |
| DATA-02 | M2 | P1 | S | Coverage report per region: cameras, `maxspeed` share by road class | DATA-01 | Report for the test region recorded |
| DATA-03 | M2 | P0 | M | Static alert tiles from OSM (cameras, bumps, rail crossings, school zones), with direction | GEO-05 | Tiles for the test region; size and count recorded |
| DATA-04 | M2 | P0 | S | Default speed limits table per country and road class | - | Table covers every country in the source; tests for five countries |
| DATA-05 | M2 | P0 | S | Country profiles and country lookup: driving side, units, sign style, default limits, camera alert legality | DATA-04 | Used by settings defaults and UX |
| DATA-06 | M3 | P1 | M | Scheduled rebuilds and publication with versioning | DATA-01, DATA-03 | Weekly rebuild runs unattended |
| DATA-07 | M5 | P1 | L | Offline map packs per region (format measured: PMTiles or MapLibre offline) | MAP-05 | Pack size per region recorded against a budget |
| DATA-08 | M5 | P1 | L | Offline routing packs (on-device Valhalla) with size and speed measured | DATA-01 | Route under 3 s on a mid-range phone or the story is closed as not viable |
| DATA-09 | M4 | P2 | M | Process for importing open camera datasets into OSM | DATA-02 | Process documented with one proposal |
| DATA-10 | M2 | P1 | S | Directional speed limits and a camera's own limit read from OSM tags | DATA-03 | Tagged test ways give the right limit per direction |
| DATA-11 | M2 | P0 | L | Road tiles from OSM: simplified geometry, speed limit, class and one-way per tile, same pipeline as alert tiles | DATA-03 | Free drive shows the limit on test streets with no route |

### PRIV: Privacy

What leaves the phone and when.

| ID | M | P | E | Story | Depends on | Done when |
|---|---|---|---|---|---|---|
| PRIV-01 | M1 | P0 | S | Data inventory: every request, what it carries, why, how to turn it off | FND-10 | Inventory in the repo, checked in review |
| PRIV-02 | M2 | P0 | S | Privacy screen: switches per data flow, clear recents and history | SET-03, PRIV-01 | Every flow in the inventory has a row or a reason |
| PRIV-03 | M2 | P0 | S | No third-party SDKs that phone home; dependency check for it | FND-08 | CI fails on a listed SDK |
| PRIV-04 | M6 | P0 | M | Traffic sharing consent flow and client rules (trip id, trimming, pause near saved places) | PRIV-01 | Review against the privacy model ADR |
| PRIV-05 | M3 | P1 | S | Opt-in drive recording for bug reports with trimmed ends and a preview before sharing | QA-03 | User sees what is shared |

### LEGAL: Terms and compliance

See the legal research of 2026-12-19.

| ID | M | P | E | Story | Depends on | Done when |
|---|---|---|---|---|---|---|
| LEGAL-01 | M2 | P0 | S | First-run safety screen with explicit acceptance, in four languages | I18N-02 | App unusable until accepted |
| LEGAL-02 | M2 | P0 | M | Terms of Use, versioned, in four languages | - | Published and linked in app |
| LEGAL-03 | M2 | P0 | M | Privacy Policy matching the data inventory | PRIV-01 | Published; store data form consistent with it |
| LEGAL-04 | M2 | P0 | S | Acceptance record and re-acceptance on a material change | LEGAL-01 | Version bump prompts again |
| LEGAL-05 | M2 | P1 | S | Location disclosure text and store declarations | LEGAL-03 | Store pre-review checklist passes |
| LEGAL-06 | M3 | P0 | S | Community guidelines for reports and voice packs | LEGAL-02 | Shown at first report and first pack install |
| LEGAL-07 | M2 | P1 | S | Speed camera note next to the switch about local law | ALERT-06, DATA-05 | Visible in the four languages |
| LEGAL-08 | M1 | P0 | S | Attribution: OpenStreetMap on the map, licenses screen generated by the build, provider attributions | MAP-01 | Attribution visible on every map |
| LEGAL-09 | M2 | P1 | S | Minimum age statement | LEGAL-02 | In terms and listing |
| LEGAL-10 | M2 | P1 | M | Lawyer review for EU, Brazil and US; operator and governing law decided | LEGAL-02, LEGAL-03 | Review recorded before the public release |
| LEGAL-11 | M3 | P1 | S | Source offer for the AGPL server in About and on the server's root page | SRV-06 | Link to the exact source of the running version |

### QA: Quality tooling

Simulator, replay and measurements.

| ID | M | P | E | Story | Depends on | Done when |
|---|---|---|---|---|---|---|
| QA-01 | M1 | P0 | M | Simulator: drive a route with speed profile, GPS noise, dropouts and deviations | NAV-01 | Generates the fixtures used by NAV tests |
| QA-02 | M1 | P0 | M | Recorder and replay of `(input, now)` logs, versioned | FND-10, APP-01 | Same recording replays to identical output |
| QA-03 | M1 | P0 | S | Fixture set: the five test routes as recordings, without private places | QA-02 | Fixtures in the repo with a privacy check |
| QA-04 | M1 | P1 | S | Snapshot review workflow (`insta`) documented | QA-02 | A changed prompt shows as a reviewable diff |
| QA-05 | M1 | P1 | S | Fuzz targets for every parser, run nightly | ROUTE-02, ROUTE-03 | Nightly job with corpus kept |
| QA-06 | M2 | P1 | M | End-to-end drive on an emulator with the simulated provider (Maestro) | QA-01, UX-04 | Runs in CI on main |
| QA-07 | M2 | P1 | S | Performance dashboard: per-fix time, frame time, memory, startup, battery per hour | NAV-15 | Numbers tracked per release |
| QA-08 | M2 | P1 | S | Provider fixture re-recording job with drift alerts | ROUTE-05 | Drift opens an issue |
| QA-09 | M3 | P2 | S | Road test protocol and checklist for release candidates | QA-06 | Used for each release |

### REL: Release

Getting it to users.

| ID | M | P | E | Story | Depends on | Done when |
|---|---|---|---|---|---|---|
| REL-01 | M1 | P0 | S | Signed internal builds from CI, installable by link | FND-08 | Maintainer installs M1 builds from CI |
| REL-02 | M2 | P0 | M | Brand assets for the new app: icon, splash, store graphics | UX-01 | Assets in the repo |
| REL-03 | M2 | P0 | M | Store listing in four languages, data safety form, content rating | LEGAL-03 | Listing ready for review |
| REL-04 | M2 | P1 | S | F-Droid submission | FND-13 | Build accepted |
| REL-05 | M2 | P1 | S | Migration guide from the legacy app (routes export and import) and legacy repo rename | ROUTE-07 | Legacy README points to the new app |
| REL-06 | M3 | P1 | S | Beta channel and feedback path without trackers | REL-03 | Testers can report with a recording attached |
| REL-07 | M4 | P2 | S | Website with docs and download | REL-03 | Published |
| REL-08 | M2 | P2 | S | README and About text in the four launch languages | I18N-02 | Each language reviewed by a native speaker |

### IOS: iOS

The second shell on the same core.

| ID | M | P | E | Story | Depends on | Done when |
|---|---|---|---|---|---|---|
| IOS-01 | M6 | P1 | M | Swift package for `dw-ffi`, XCFramework build in CI | FND-04 | A Swift test calls `handle` |
| IOS-02 | M6 | P1 | L | SwiftUI shell: home, drive HUD, routes, settings rendering the same view models | IOS-01 | Drawn route flow works on iOS |
| IOS-03 | M6 | P1 | M | Location, speech, background and MapLibre on iOS | IOS-01 | Guidance with the screen locked |
| IOS-04 | M6 | P2 | L | CarPlay | IOS-02 | Runs in the CarPlay simulator |
