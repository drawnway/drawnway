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

## Why

Navigation apps decide the route for you. Draw your own in Google My Maps, or record a track,
and they will still pull you onto the streets they prefer. Drawnway does the opposite: it takes
your line as the route, speaks the turns along it, and when you leave it, guides you back to it
instead of computing a new one.

What Drawnway will do:

- Import a route drawn in Google My Maps (KML, KMZ) or a GPX, TCX, GeoJSON or TomTom ITN file,
  and keep it in the app's route library.
- Navigate it with voice, following the drawn line exactly.
- Guide you back to the line when you leave it, instead of computing a new route.
- Keep a short library of saved routes you can start in one tap.
- Work in any country and in your language: English, Brazilian Portuguese, Spanish and
  Simplified Chinese ship together.

Free and open source. No ads, no selling of user data, no account needed.

## Status

Early development, no app release yet. The navigation core is written in Rust, and everything
in it runs and is tested without a phone:

| Crate | What it does today |
|---|---|
| [`dw-geo`](core/crates/dw-geo) | Validated coordinates, units, lines with projection and slicing, a spatial index, map tile counts for an area, day or night from the sun |
| [`dw-route`](core/crates/dw-route) | Route model, readers for untrusted route files (GPX, KML, KMZ, TCX, GeoJSON, ITN), turns inferred from the shape of a line |
| [`dw-nav`](core/crates/dw-nav) | Finds the position on the route, announces maneuvers in stages, detects off route, wrong way and arrival |
| [`dw-voice`](core/crates/dw-voice) | Turns a maneuver into a spoken sentence in four languages, from [Fluent](https://projectfluent.org) files |
| [`dw-app`](core/crates/dw-app) | The app as one pure function: inputs in, events and effects out, with the speech queue |
| [`dw-ffi`](core/crates/dw-ffi) | The one interface the apps call, exported to Kotlin with [UniFFI](https://mozilla.github.io/uniffi-rs/) |

The Android app in [`apps/android`](apps/android) is a first, minimal shell around that core:
it shows the map, opens a route file, draws the route, follows it with the device GPS and speaks
the prompts with the system voice. Guidance continues with the screen off. If you allow
notifications, the next turn appears there with a button to stop navigation.
While driving, the panel shows your speed, the arrival time and the time and distance left. A
speed you choose turns the speed red and sounds a warning. The app says when the GPS signal is
gone, and shows the distance, the time and the average and top speed on arrival. A trip the app
was closed under is offered again.
A trip can be paused and continued, from the panel or from the notification. Tapping the turn
banner says the instruction again. Off the route, the banner shows how far away the line is, and
the phone vibrates. Ending a trip asks once, and the expected arrival time can be sent to
another app. A demo drive lets a route drive itself, to try the app with no trip to make.
A side menu holds every choice: how much the voice says, how loud, and, on Android 9 or later,
where it plays (the car over Bluetooth or the phone speaker), the speed warning and how far over
the speed it starts, kilometers or miles, the language, light or dark (by the sun where you
are, by default), north at the top, how
close the map sits, a battery saver, and the vehicle shown on the map (car, SUV, motorcycle or
arrow, in six colors). It also lists the trips driven, kept on the device only.
Saved routes show a small drawing of their line and can be searched by name, sorted, renamed,
driven in reverse, shared as the file kept or as GPX, and opened from another app. The choices
and the routes can be saved to one backup file and restored.
The map can be kept on the device: the area on screen, or the surroundings of the route that is
open, one part per tap. A kept area draws with no network. Downloads follow the limits of the
public map server (see [Map](#map)).
A place with no address can be found by its coordinates: typed or pasted as decimal degrees,
as degrees, minutes and seconds, as a plus code, or as a link from a map site, opened from a
`geo:` link, shared as text from another app, or pressed on the map. The text is read on the
device. A place can be saved with a name, copied, shared, handed to another app, and have the
map around it kept for when there is no network. Saved places go into the backup.
The first start asks you to agree to short safety terms, then shows a tour of two screens that
the menu can show again. A privacy page in the menu says where each kind of data goes.

Not there yet: guidance to a place, address search, calculated routes, and offline search and
routing.

Open work is tracked in [issues](https://github.com/drawnway/drawnway/issues), and questions are
welcome in [discussions](https://github.com/drawnway/drawnway/discussions).

## How it is built

- **A pure core.** The core does no I/O, reads no clock and starts no threads. The platform
  feeds it positions and answers, and it returns what happened and what to do next. The same
  drive replayed twice gives the same result, on a phone or in a test.
- **A thin shell.** The Android app (Kotlin, Jetpack Compose) draws the screens and does the
  I/O the core asks for. [MapLibre](https://maplibre.org) renders the map and
  [Valhalla](https://github.com/valhalla/valhalla) computes routes when you do not bring one.
- **Text is data.** Every sentence lives in a translation file, so a new language needs no
  code change.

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

Contributions are welcome, including AI-assisted ones. Start with
[CONTRIBUTING.md](CONTRIBUTING.md) and the [code of conduct](CODE_OF_CONDUCT.md). Report
security issues privately, as described in [SECURITY.md](SECURITY.md).

## License

| What | License |
|---|---|
| Source code in this repository | [Apache-2.0](LICENSE) |
| Logo and artwork in `docs/assets` | Apache-2.0, see the note below |
| Map data | © [OpenStreetMap contributors](https://www.openstreetmap.org/copyright), ODbL |
| Driving map styles | [Apache License 2.0](LICENSE) |
| Map tiles | [OpenFreeMap](https://openfreemap.org) © [OpenMapTiles](https://www.openmaptiles.org) |

The name Drawnway and its logo identify this project. Forks are welcome under the license;
please use a different name and logo for a modified app you distribute.

## History and credits

The first Drawnway app was a hard fork of [OsmAnd](https://github.com/osmandapp/OsmAnd). It is
archived, read-only, at
[drawnway/drawnway-android](https://github.com/drawnway/drawnway-android), and none of its code
is used here. [PROJECT.md](PROJECT.md) keeps the plan and audit of that first app. See
[AUTHORS.md](AUTHORS.md) for credits.
