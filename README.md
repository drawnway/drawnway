<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/assets/logo-dark.svg">
    <img src="docs/assets/logo.svg" alt="Drawnway" width="420">
  </picture>
</p>

<p align="center">
  <strong>Turn-by-turn navigation that follows the exact route you drew.</strong>
</p>

<p align="center">
  <a href="https://github.com/drawnway/drawnway/actions/workflows/ci.yml"><img alt="CI" src="https://github.com/drawnway/drawnway/actions/workflows/ci.yml/badge.svg?branch=main"></a>
  <a href="https://github.com/drawnway/drawnway/actions/workflows/security.yml"><img alt="Security" src="https://github.com/drawnway/drawnway/actions/workflows/security.yml/badge.svg?branch=main"></a>
  <a href="LICENSE"><img alt="License: Apache-2.0" src="https://img.shields.io/badge/license-Apache--2.0-blue"></a>
  <img alt="Rust 1.88 or newer" src="https://img.shields.io/badge/Rust-1.88%2B-B7410E?logo=rust&logoColor=white">
  <img alt="Platform: Android" src="https://img.shields.io/badge/platform-Android-3DDC84?logo=android&logoColor=white">
  <img alt="Languages: English, Portuguese, Spanish, Chinese" src="https://img.shields.io/badge/languages-en%20%7C%20pt--BR%20%7C%20es%20%7C%20zh--CN-informational">
  <img alt="Status: early development" src="https://img.shields.io/badge/status-early%20development-orange">
  <a href="CONTRIBUTING.md"><img alt="PRs welcome" src="https://img.shields.io/badge/PRs-welcome-brightgreen"></a>
  <a href="CONTRIBUTING.md#ai-assisted-contributions-are-welcome"><img alt="AI-assisted contributions welcome" src="https://img.shields.io/badge/AI--assisted%20PRs-welcome-8A2BE2"></a>
</p>

No rerouting through side streets the app thinks are faster: the line you drew is the route.

<p align="center">
  <img src="docs/assets/screens/route.png" alt="Ways to a place, each with the reason to choose it" width="24%">
  <img src="docs/assets/screens/drive.png" alt="Driving into a roundabout: the map comes closer and the banner shows the roads of the junction" width="24%">
  <img src="docs/assets/screens/check.png" alt="A drawn route checked against the map: the wrong ways are ticked, to be recalculated before the start" width="24%">
  <img src="docs/assets/screens/menu.png" alt="The menu, with the choices in groups" width="24%">
</p>

Free and open source. No ads, no selling of user data, no account.

## Why

Navigation apps decide the route for you. Draw your own in Google My Maps, or record a track,
and they will still pull you onto the streets they prefer. Drawnway does the opposite: it takes
your line as the route, speaks the turns along it, and when you leave it, guides you back to it
instead of computing a new one. No route yet? Draw one in the app, or see there which free sites
save one as a file.

It also finds the way for you when you bring no line, and there the comfortable route comes
before the shortest one.

## What other apps do not do

- **Follows your line exactly.** Import a route drawn in Google My Maps (KML, KMZ) or a GPX,
  TCX, GeoJSON or TomTom ITN file. Off the line, the app shows how far it is and leads you back.
- **Checks a drawn route against the map.** A stretch with no road, or the wrong way down a
  one-way street, is listed with its place. You choose what is recalculated and what stays as
  drawn. Only a part where cars may not go has to be recalculated, when there is a way around.
- **Routes for comfort.** Route styles prefer wide roads and crossings with traffic lights.
  The shortest way is one of the choices, not the only one.
- **Stops in the order that makes the shortest trip.** Up to eight stops, numbered on the map,
  moved by hand or put in the best order in one tap. A stop can be left out on the way.
- **Streets you never want.** Keep a list of streets, spots and areas to stay away from. Every
  calculated route goes around them, and a route you bring asks before anything changes.
- **Fits the vehicle.** A van, a motorhome or a truck gives its height, width, length and
  weight, and the route keeps clear of what it does not fit.
- **Works with no network.** Keep the map around a route or of the area on screen. A route
  opened once is followed again offline.
- **Your voice.** Voice packs made by anyone, with no code inside, and a recorder for your own.
- **Nothing leaves the phone unasked.** A privacy page says where each kind of data goes.

## Features

**Driving.** Voice guidance in stages, a turn banner, a 3D or 2D map, a close view of a hard
junction in the banner and on the map, speed and the limit of the road (signed, or estimated for the country and marked so),
a warning speed you choose, speed camera alerts, arrival time, pause and continue, guidance
with the screen off and in the notification, a demo drive.

**Routes.** A library with a drawing of each line, search, sort, rename, reverse, share as the
file kept or as GPX, open from another app. Other routes to choose from. Places along the way
(fuel, charging, food, parking) and parking near the destination. Sample routes between
landmarks of eight cities in [`docs/samples`](docs/samples).

**Places.** Search by name or address. Coordinates typed as decimal degrees, as degrees, minutes
and seconds, as a plus code or as a map link, from a `geo:` link, or pressed on the map.

**Your car.** A vehicle on the map in several shapes and colors. If you run your own
[Traccar](https://www.traccar.org) server, the app shows where the car is and takes you there.

**Yours to set.** Every feature has its switch, in one menu in groups. English, Brazilian
Portuguese, Spanish and Simplified Chinese ship together. Choices and routes go into one backup
file. A short tour on the first start, shown again from the menu.

## Status

Early development, no app release yet: build it from source (see [Build](#build)). In progress:
rules for license plate restrictions by city, red light and average speed data, wider coverage
of the color-blind option. Not there yet: routing and search with no network, live traffic,
iPhone.

Open work is tracked in [issues](https://github.com/drawnway/drawnway/issues), and questions are
welcome in [discussions](https://github.com/drawnway/drawnway/discussions).

## Technology

- **A pure Rust core.** It does no I/O, reads no clock and starts no threads. The platform
  feeds it positions and answers, and it returns what happened and what to do next. The same
  drive replayed twice gives the same result, on a phone or in a test. An iPhone app can sit on
  the same core.
- **A thin shell.** The Android app (Kotlin, Jetpack Compose) draws the screens and does the
  I/O the core asks for.
- **Mature open engines.** [MapLibre](https://maplibre.org) renders the map.
  [Valhalla](https://github.com/valhalla/valhalla) computes routes when you do not bring one.
  Map data is [OpenStreetMap](https://www.openstreetmap.org).
- **Free public services, used politely.** Map tiles from [OpenFreeMap](https://openfreemap.org),
  routes from the [FOSSGIS](https://www.fossgis.de) Valhalla server, search from
  [Photon](https://photon.komoot.io), places from Overpass. Requests are made only when you ask,
  at the pace each server allows, with a spare server when one is down.
- **Text is data.** Every sentence lives in a translation file, so a new language needs no
  code change. Camera positions come from
  [`drawnway/roadside-data`](https://github.com/drawnway/roadside-data), in a
  [documented format](docs/roadside-data-format.md).

| Crate | What it does |
|---|---|
| [`dw-geo`](core/crates/dw-geo) | Validated coordinates, units, lines with projection and slicing, a spatial index, map tile counts, day or night from the sun |
| [`dw-route`](core/crates/dw-route) | Route model, readers for untrusted route files, turns inferred from the shape of a line, requests to and answers from the route service |
| [`dw-nav`](core/crates/dw-nav) | Finds the position on the route, announces maneuvers in stages, detects off route, wrong way and arrival |
| [`dw-voice`](core/crates/dw-voice) | Turns a maneuver into a spoken sentence in four languages, from [Fluent](https://projectfluent.org) files |
| [`dw-app`](core/crates/dw-app) | The app as one pure function: inputs in, events and effects out, with the speech queue |
| [`dw-ffi`](core/crates/dw-ffi) | The one interface the apps call, exported to Kotlin with [UniFFI](https://mozilla.github.io/uniffi-rs/) |

## Community

Drawnway is built in the open and wants help: a translation, a voice pack
([how](docs/voice-packs.md)), camera data for your country, a default speed limit that is wrong
([table](docs/default-speed-limits.md)), a bug, a feature. AI-assisted contributions are
welcome. Start with [CONTRIBUTING.md](CONTRIBUTING.md).

## Build

The core lives in `core/`. With [rustup](https://rustup.rs) installed (the toolchain version is
pinned and installs itself):

```
cd core
cargo test
```

The Android app lives in `apps/android`. It needs JDK 17 or newer, the Android SDK and NDK
(`ANDROID_NDK_HOME` set), and two Rust tools. Gradle builds the core and generates its Kotlin
bindings on its own:

```
rustup target add aarch64-linux-android x86_64-linux-android
cargo install cargo-ndk --locked
cd apps/android
./gradlew :app:assembleDebug
```

[CONTRIBUTING.md](CONTRIBUTING.md) lists the checks CI runs and how to run them locally.

## Map

MapLibre draws the map using Drawnway's day and night driving styles, bundled under
`apps/android/app/src/main/assets/styles/`. The styles load OpenMapTiles vector tiles and
label glyphs from [OpenFreeMap](https://openfreemap.org). To use a different tile server,
change the source and glyph URLs in both styles. To use a hosted style, set
`MAP_STYLE_DAY` or `MAP_STYLE_NIGHT` in `apps/android/app/build.gradle.kts` to its HTTPS URL.

If you change the server, two things follow. An offline map is downloaded for the day style and
shown in either, so the day and night styles must read the same tile and glyph URLs: a unit
test checks this for the bundled styles. And the privacy page names OpenFreeMap as the server
that sees map requests: change the `privacy_map` text in each language to name yours, and
follow its terms for offline downloads in place of the limits below.

Offline areas are downloaded from the same server, under the
[OpenFreeMap terms](https://openfreemap.org/tos/): each download is started by the person using
the app, is refused above 3,000 tiles, and runs alone, with a pause before the next one. The
50 MB limit is counted where the bytes are read: MapLibre makes its requests through a client
of the app that refuses the next request, and stops reading an answer, once a download has read
50 MB. What the system took off the wire before the app read it, a few kilobytes per
connection, is outside that count. If you point the app at another server, check its terms and adjust the limits in
`OfflineMaps.kt`.

## Contributing

Start with [CONTRIBUTING.md](CONTRIBUTING.md) and the [code of conduct](CODE_OF_CONDUCT.md).
Report security issues privately, as described in [SECURITY.md](SECURITY.md).

## License

| What | License |
|---|---|
| Source code in this repository | [Apache-2.0](LICENSE) |
| Logo and artwork in `docs/assets` | Apache-2.0, see the note below |
| Map data | © [OpenStreetMap contributors](https://www.openstreetmap.org/copyright), ODbL |
| Default speed limits table (`core/crates/dw-route/data/default-limits.csv`) | Values from the OpenStreetMap wiki, [CC BY-SA 2.0](https://creativecommons.org/licenses/by-sa/2.0/), see [the note](docs/default-speed-limits.md) |
| Driving map styles | [Apache License 2.0](LICENSE) |
| Map tiles | [OpenFreeMap](https://openfreemap.org) © [OpenMapTiles](https://www.openmaptiles.org) |

The name Drawnway and its logo identify this project. Forks are welcome under the license;
please use a different name and logo for a modified app you distribute.

## Credits

Drawnway is written from scratch. See [AUTHORS.md](AUTHORS.md) for credits.
