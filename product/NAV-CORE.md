# Drawnway 2: the navigation core

Status: design, 2026-12-19, revised after an architecture review the same day. This is the part
that replaces what Ferrostar does: crates `dw-geo`, `dw-route`, `dw-nav`, `dw-voice`, and the
`alerts` and `traffic` modules of `dw-app`. Type sketches are illustrative; the real code follows
`rust-patterns` (no `unwrap`, newtypes, exhaustive `match`).

All numbers in this document are starting values. They live in one constants table per crate and
are tuned on the replay fixtures.

## 1. Route model (`dw-route`)

One immutable route, shared by `Arc`. Geometry is stored once; everything else points into it.

```rust
pub struct Route {
    pub id: RouteId,
    pub source: RouteSource,
    pub line: Polyline,                 // one geometry, cumulative distance per vertex
    pub index: SegmentIndex,            // built once, in prepare_route
    pub maneuvers: Vec<Maneuver>,       // ordered, each anchored at a distance along the line
    pub attrs: SegmentTable,            // run-length encoded attributes over distance ranges
    pub waypoints: Vec<Waypoint>,
    pub summary: RouteSummary,
}

pub enum RouteSource {
    Calculated { profile: Profile },
    Drawn { original: Polyline, matched: MatchQuality },   // original is for display only
}

pub struct Maneuver {
    pub at: Meters,                     // distance along the line
    pub kind: ManeuverKind,             // Turn, Fork, Merge, Roundabout { exit }, Arrive, Depart ...
    pub modifier: Option<Modifier>,     // Left, SlightRight, UTurn ...
    pub street: Option<StreetName>,     // name and ref, not a sentence
    pub exit: Option<ExitInfo>,
    pub lanes: Vec<Lane>,
    pub toward: Option<String>,
}

pub struct SegmentAttrs {
    pub speed_limit: Option<SpeedLimit>, // value, unit, source: Signed | Default
    pub free_flow: Option<Kph>,
    pub typical: Option<Kph>,
    pub road_class: Option<RoadClass>,
    pub toll: bool,
    pub tunnel: bool,
    pub country: Option<CountryCode>,
}

/// Expected speed over distance ranges. Produced by traffic, consumed by the ETA.
pub struct SpeedProfile { ranges: Vec<(Meters, Meters, Kph)> }

/// Where the car is, for consumers that must not know the engine.
pub struct PathPosition<'a> {
    pub snapped: LatLng,
    pub bearing: Bearing,
    pub speed: Kph,
    pub along: Option<Meters>,
    pub route: Option<&'a Route>,
}
```

- A maneuver is data, never a sentence. Text and speech are produced later by `dw-voice`.
- `SegmentTable::at(distance) -> &SegmentAttrs` is a binary search over ranges.
- `dw-route` parses user formats only: `DrawnLine::from_gpx`, `from_kml`. Vendor responses are
  parsed in `dw-app::providers`, which fill a `RouteBuilder`.

### Drawn routes

A drawn route starts as a bare line, often sparse: a line clicked in My Maps is a chain of long
chords. It is first densified to one point every 10 m. Then:

1. **Matched (online).** The line is sent to Valhalla `trace_route` in chunks (500 shape points,
   50 points of overlap, both checked against the server's trace limits) and the results are
   stitched. For each matched point the gap to the drawn line is measured. A stretch of at least
   200 m whose gap exceeds `max(25 m, 0.25 x local chord length)` is rejected: there the drawn
   geometry is kept and joined to the matched parts with straight connectors
   (`MatchQuality::Partial`).
2. **Inferred (offline, or for rejected stretches).** Turns come from geometry: heading change
   over a 30 m window, with thresholds per modifier (slight 20°, turn 45°, sharp 120°, U-turn
   160°) and a minimum spacing. No street names, lanes or limits; country defaults apply.

Progress, deviation and prompts always use the final line. The original drawn line is kept only
to draw it on the map. Either way the route is `RouteSource::Drawn`, which selects the
drawn-route policies below.

## 2. State (`dw-nav`)

`dw-nav` owns a trip and nothing else. Idle, preview and arrival screens are `dw-app` modes.

```rust
pub struct Trip {
    pub route: Arc<Route>,
    pub cursor: Cursor,
    pub matcher: MatcherState,
    pub deviation: DeviationState,
    pub scheduler: SchedulerState,      // which announcements were made
    pub reroute: RerouteState,
    pub stats: TripStats,               // includes distance actually traveled
    pub next_waypoint: usize,
    pub paused: bool,
}

pub struct Cursor {
    pub along: Meters,                  // distance along the line
    pub segment: u32,
    pub maneuver: u32,                  // next maneuver index
    pub confidence: Confidence,         // High | Low | Lost
}

impl NavEngine {
    pub fn update(&self, trip: &mut Trip, fix: &Fix, now: Timestamp, out: &mut Vec<NavEvent>);
    pub fn on_timer(&self, trip: &mut Trip, now: Timestamp, out: &mut Vec<NavEvent>);
    pub fn next_deadline(&self, trip: &Trip, now: Timestamp) -> Option<Timestamp>;
}

/// No route: position on the road network from road tiles.
pub struct FreeDrive { /* matcher state over nearby road segments */ }
```

`next_deadline` is how `dw-app` knows what single timer to arm (ARCHITECTURE section 2.2).

## 3. Per-fix pipeline

```mermaid
flowchart TD
  F[Fix] --> Q{Quality gate}
  Q -- rejected --> DR[Dead reckoning]
  Q -- ok --> M[Matcher]
  DR --> P
  M --> P[Progress and cursor]
  P --> D[Deviation]
  D --> R[Reroute policy]
  P --> S[Announcement scheduler]
  R & S --> O[NavEvents]
```

Order matters and differs from Ferrostar: match first, then advance, then judge deviation on the
new position. Alerts and ETA are not in this pipeline. `dw-app` runs them after it, from the
resulting `PathPosition`.

### 3.1 Quality gate

Reject a fix when accuracy is worse than 50 m, when it implies more than 70 m/s from the last
accepted fix, or when its own time is not after the previous fix's time. After 2 consecutive
rejections the reference fix is reset, so one bad accepted fix cannot poison the gate. Three
rejections in a row, or 3 s without any fix, set `Confidence::Low` and start dead reckoning.

### 3.2 Matcher

Goal: the position along the route line, robust to parallel roads, loops, out-and-back routes and
starting mid-route.

- Candidates: projections of the fix on every line segment within `max(40 m, 2 x accuracy)`,
  from the spatial index. Not only the current step.
- Score per candidate: lateral distance, heading difference against the segment bearing (ignored
  under 2 m/s, where GPS heading is noise), and continuity with the predicted position
  `along + speed x dt`.
- Continuity is symmetric. A candidate whose `along` differs from the prediction by more than
  `max(100 m, 2 x speed x dt)`, forward or backward, is accepted only after 3 consistent fixes
  with heading agreement once the speed is over 2 m/s. This stops a jump to the return leg of an
  out-and-back route as much as a jump backwards on a route that crosses itself.
- First match: the whole line is considered; on a tie the smallest `along` wins, so a loop route
  starts at its start.
- Smoothing: an alpha-beta filter on `along` and speed.
- Output: `along`, snapped `LatLng`, bearing of the line, `Confidence`.

Fixtures required: loop (start equals end), out-and-back with a turnaround, figure eight,
parallel carriageways, mid-route start.

### 3.3 Dead reckoning

With no usable fix (tunnel, urban canyon), `along` advances at the last smoothed speed, capped at
the segment speed limit and halved every 15 s, for at most 60 s. `Confidence` is `Low`, then
`Lost`, and `GpsLost` is emitted once.

While confidence is not `High`, the scheduler may announce "far" and "prepare" but never "now".
Announcements made under dead reckoning are provisional and may be repeated once. The first
accepted fix after `GpsLost` resets the cursor immediately, with no continuity wait.

### 3.4 Deviation

```rust
pub enum DeviationState {
    OnRoute,
    Leaving { since: Timestamp, max: Meters },
    OffRoute { since: Timestamp, lateral: Meters, rejoin: Option<RejoinHint> },
}
```

- Enter: lateral distance over the enter threshold for 2 consecutive fixes or 3 s.
- Leave: lateral distance under the exit threshold and heading within 60° of the line.
- Thresholds: enter 50 m and exit 30 m for drawn routes; enter `max(35 m, 2 x accuracy)` and
  exit 20 m for calculated routes. Property test: after entering `OffRoute`, at least one fix
  below the exit threshold is needed to leave it.
- Wrong way: moving along the line in reverse for 5 s at over 3 m/s emits `WrongWay`.

### 3.5 Reroute policy

```rust
pub enum ReroutePolicy { Never, Ask, Automatic }
```

| Source | Off route | Faster route or closure ahead |
|---|---|---|
| Drawn | `Never`. Emit `OffRoute` with a `RejoinHint` (nearest point ahead on the line, bearing, distance). A short path back to the line may be requested; it is shown as guidance and never replaces the route | Warn only |
| Calculated | `Automatic` by default: `RerouteNeeded`, rate limited (not before 8 s after the last request and 50 m of movement) | `Ask`: prompt with the minutes saved; the user sets the default answer |

`dw-app` turns `RerouteNeeded` into an HTTP effect and remembers it as the pending reroute. When
the prepared route arrives, `Trip::replace_route` swaps the `Arc<Route>` and re-seeds the cursor,
keeping the matcher state so the puck does not jump.

### 3.6 Announcement scheduler

The engine decides when something must be said and emits a typed fact. It does not build text.

```rust
pub enum Stage { Far, Prepare, Now, Then }
NavEvent::Announce { maneuver: u32, stage: Stage, provisional: bool }
```

| Stage | Trigger (default) |
|---|---|
| Far | 2 km on motorways, 1 km elsewhere, only if the leg is long enough |
| Prepare | `max(300 m, 20 s at current speed)` |
| Now | speech must end 3 s before the maneuver |
| Then | chained to "Now" when the next maneuver is under `max(150 m, 6 s)` after |

- Triggers are times, not distances at the last fix. The engine predicts when the trigger point
  will be crossed and, when that falls before the next expected fix, reports it through
  `next_deadline` so a timer fires it. At 120 km/h a fix arrives every 33 m; waiting for one makes
  "now" late.
- "Now" starts early enough to finish: `dw-app` passes the estimated speech length of the
  rendered prompt (characters times a per-locale rate) to the scheduler.
- `SchedulerState` remembers what was announced per maneuver. A reroute recomputes it. Nothing
  repeats unless it was provisional or the user asks ("repeat").
- The banner is state, not an event: `DriveView` shows the next maneuver, distance, lanes, and
  the maneuver after it when close.

### 3.7 ETA

```rust
pub fn eta(trip: &Trip, live: Option<&SpeedProfile>, now: Timestamp) -> Eta;
```

Remaining time is the sum over remaining ranges of `length / expected speed`. Expected speed is,
in order: the live `SpeedProfile` passed in by `dw-app`, the segment's typical speed, its
free-flow speed, its speed limit times a road-class factor. For an inferred drawn route with none
of these: the trip's own moving average once 2 minutes have been driven, else 50 km/h. The ETA is
recomputed when the profile changes and at most every 10 s otherwise, and the displayed minute is
smoothed so it does not flicker.

## 4. Events

```rust
pub enum NavEvent {
    Announce { maneuver: u32, stage: Stage, provisional: bool },
    ManeuverPassed { index: u32 },
    WaypointReached { index: usize },
    OffRoute { lateral: Meters, rejoin: Option<RejoinHint> },
    BackOnRoute,
    WrongWay,
    RerouteNeeded(RerouteRequest),
    GpsLost,
    GpsRecovered,
    Arrived(TripSummary),
}
```

Events are facts, emitted once. The shell never diffs snapshots to find out what happened.

Arrival requires all of: `along` within 30 m of the end, at least half of the route length
actually traveled since the start, and every waypoint reached in order. A loop route therefore
cannot arrive at its own start.

## 5. Alerts (`dw-app::alerts`)

```rust
pub struct Alert {
    pub id: AlertId,
    pub kind: AlertKind,
    pub origin: AlertOrigin,            // StaticMap | Community | Provider | Traffic
    pub position: AlertPosition,        // Point | Stretch { from, to }
    pub direction: Option<Bearing>,     // which way it applies
    pub valid: TimeRange,
    pub confidence: Confidence,
    pub detail: AlertDetail,            // limit for a camera, lanes blocked for a crash ...
}

pub enum AlertKind {
    SpeedCamera, RedLightCamera, AverageSpeedZone,
    Police, Crash, Hazard(HazardKind), RoadWorks, Closure,
    TrafficJam, SpeedBump, RailCrossing, SchoolZone, Toll,
}

impl AlertEngine {
    pub fn update(&self, state: &mut AlertState, pos: &PathPosition, candidates: &[Alert],
                  now: Timestamp, out: &mut Vec<AlertEvent>);
}
```

The set of origins is closed, so it is an `enum`, not a trait. `dw-app` gathers the candidates
(prepared alert tiles, community tiles, provider incidents, jams derived from route traffic) and
passes one slice. The engine never loads anything; when the corridor moves, `dw-app` emits the
effects that fetch the missing tiles.

Pipeline per fix, the same for a route, a drawn route and free drive:

1. **Place** each candidate on the path ahead: on the route line when `pos.route` is set, or on
   the road-ahead cone (bearing ±30°, 1.5 km) in free drive. Alerts for the opposite direction
   are dropped using `direction`.
2. **Merge** duplicates (same kind within 50 m) and keep the highest confidence.
3. **Rank** by distance and severity; the HUD shows at most two, the voice speaks one at a time.
4. **Advance the lifecycle** per alert: `Ahead` (on the map), `Approaching` (chip and voice, at a
   speed-scaled distance: 600 m or 20 s), `At`, `Passed`. On `Passed`, community alerts may ask
   for confirmation, at most one prompt per 2 minutes.

A time cap bounds the work per fix; candidates beyond it wait for the next fix.

The speed monitor is separate: a small stateful struct, not an alert source. It compares the
smoothed speed with the limit of the current segment (route attributes, or the road tile in free
drive) plus the user's tolerance, with hysteresis (enter after 3 s over, leave 3 km/h under), and
emits one event per episode. It runs from the per-fix path, so it works with the screen off.

```rust
pub enum AlertEvent {
    Approaching { alert: AlertId, distance: Meters },
    Passed { alert: AlertId },
    AskConfirmation { alert: AlertId },
    SpeedingStarted { limit: SpeedLimit, speed: Kph },
    SpeedingEnded,
}
```

Each kind has one switch and one sound switch in settings. Camera kinds also follow the country
profile (allowed, zone only, forbidden). Adding a kind means: a variant, its prompt keys, an
icon, a default distance.

## 6. Traffic (`dw-app::traffic`)

- First source: the provider is asked about the route itself and answers with sections of
  congestion and delay along it. Sections map straight to `along` ranges, so no matching between
  the provider's road network and ours is needed.
- `RouteTraffic`: congestion level and speed per distance range, with a fetch time and a TTL. It
  feeds the HUD strip, the map gradient, and `speed_profile()` for the ETA.
- `evaluate(current, alternatives) -> Option<FasterRoute>`: an alternative is offered only if it
  saves at least 3 minutes and 10% of the remaining time, and not again for 5 minutes after being
  declined. This is the only place alternatives are judged.
- Jams ahead become `Alert`s with `AlertOrigin::Traffic`, built in `dw-app`.
- Network-wide snapshots keyed by segment come with our own crowdsourced speeds (M6), where the
  server does the matching.

## 7. Voice (`dw-voice`)

```rust
pub fn prompt_for(a: &Announce, route: &Route, v: Verbosity) -> Option<Prompt>;
pub fn render(p: &Prompt, locale: &Locale, pack: Option<&VoicePack>) -> Utterance;

pub struct Prompt { pub key: PromptKey, pub args: PromptArgs, pub priority: Priority }

pub enum Utterance {
    Tts { text: String, locale: Locale },
    Clips { files: Vec<ClipRef>, fallback_text: String },
}
```

- `dw-voice` turns typed facts into prompts. Verbosity is applied here, because it is rendering:
  `Full`, `Less` (no "far", no street names), `AlertsOnly`, `Mute`. Alert prompts are built in
  `dw-app` from the same catalog keys, so `dw-voice` never sees alert types.
- `dw-app` owns the speech queue: priorities, expiry, and one `Speak` effect at a time. An alert
  can interrupt a "far" prompt; nothing interrupts "now".
- Grammar lives in Fluent (`.ftl`) files per locale: plurals, gender, word order. The four launch
  locales are embedded at compile time. Numbers use the locale's separators ("0,5 km").
- Distances are rounded for speech by a per-unit table (10 m steps under 100 m, 50 m under 500 m,
  100 m under 1 km, 0.1 km steps above).
- A voice pack is data: `manifest.json` (id, language, author, license, version) and a phrase
  table mapping prompt keys and number tokens to clips. Missing keys fall back to TTS. A pack
  contains no code and cannot change logic.
- Street names are spoken by TTS only when the TTS voice matches the name's language, otherwise
  dropped from speech and kept on the banner.

## 8. Replay and simulation (`dw-sim`)

- **Recorder:** every `(Input, now)` the core receives during a drive, after a header with the
  core version, input schema, configuration and settings. Opt-in, ends trimmed, exported by the
  user. A bug report is a file we can replay.
- **Replay:** feeds a recording to `step` and compares the event and effect stream with a stored
  snapshot.
- **Simulator:** drives a route at a speed profile with configurable GPS noise, dropouts, tunnels
  and deliberate deviations. It generates the fixtures for scheduler and deviation tests.
- **CLI:** `dw replay drive.dwr`, `dw simulate route.gpx --noise 8 --speed 50`, `dw inspect
  route.gpx`, `dw voice check pack/`.

## 9. Acceptance for the core

| Check | Target |
|---|---|
| Reroutes on a drawn route across all fixtures | 0 |
| Off-route flapping with 8 m noise, 1 hour simulated | 0 transitions on route |
| Start mid-route | First match within 3 fixes |
| Loop, out-and-back and figure-eight fixtures | No skipped maneuver, no early arrival |
| Speech for "now" ends before the maneuver at 30, 60, 120 km/h | 2 to 5 s before |
| Announcement repeated without a reroute or a provisional mark | Never |
| GPS back after a 40 s tunnel with a jam inside | No "now" spoken for a maneuver not yet reached |
| Core time per fix, 800-point route | under 1 ms on a mid-range phone |
| Core time for any other input | under 5 ms |
| Allocations per fix | under 20 |
| Panics under fuzzing of all parsers, 10 minutes each | 0 |
| Same recording replayed twice | Identical output |
