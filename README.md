<p align="center">
  <img src="docs/assets/logo.svg" alt="Drawnway" width="420">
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

You know a better way than the app does. Draw it, and Drawnway drives you along it, turn by
turn, by voice. It never swaps your line for a "faster" one.

<p align="center">
  <img src="docs/assets/screens/home.png" alt="The first screen: the map, the search and four ways to begin" width="19%">
  <img src="docs/assets/screens/route.png" alt="Ways to a place. The one through a street you avoid is locked, with a button to let it through on this trip" width="19%">
  <img src="docs/assets/screens/drive.png" alt="Driving into a roundabout: the map comes closer and the banner shows the roads of the junction" width="19%">
  <img src="docs/assets/screens/check.png" alt="A drawn route checked against the map: the wrong ways are ticked, to be recalculated before the start" width="19%">
  <img src="docs/assets/screens/menu.png" alt="The menu, with the choices in groups" width="19%">
</p>

Free and open source, with no ads and no account. Your data is not sold.

## Why

Navigation apps decide the route for you. You can draw a better one on a map site or record it
as a track, and the app still pulls you onto the streets it prefers. In Drawnway your line is
the route. Leave it by mistake and the app takes you back to it.

If you have no route yet, draw one in the app or ask for a way to an address. The app offers
the comfortable way and the short way, says what each one costs you, and you pick.

## What you can do with it

| You want to | With Drawnway |
|---|---|
| Take the scenic road on Sunday, when the highway saves 20 minutes | Draw the scenic road, in the app or on Google My Maps. The highway is not suggested again on the way. With no line of your own, ask for a road with more curves |
| Never drive through an area where you do not feel safe | Mark the area on the map once. Every route the app calculates goes around it, and if the only way back to your line goes in, it tells you. A route you import warns you that it goes in, and asks |
| Avoid the street that floods, or only the bad half of it | Add the street to your list, or mark only a stretch of it with two taps on the map. It counts for every trip after that, or only at the hours you set. A faster way through it is still shown, locked and with its time, and one tap lets it through on this trip |
| Learn to drive, or just hate crossing an avenue with no traffic light | Pick the route with wide roads and crossings at lights, even if it is longer |
| Do the round: school, market, pharmacy, home | Add up to eight stops and put them in the best order in one tap. Skip one on the way if plans change |
| Use the route a friend, a club or a tour guide sent you | Open the file and press Start. A stretch the wrong way down a one-way street is found before you drive it. Not at its start? The app calculates the way there and leaves their line as it is |
| Drive electric farther than one charge | Give your battery in the settings. The map shows how far the charge should go from where you are. Each route says whether it should last, and looks for chargers on the way and for how long to stop. It knows the chargers that are on the open map |
| Keep the way you just drove | Tap "Record route" and drive. At the end it is saved as a route you can follow again |
| Plan a tour for the weekend | Tap the map, drag the line, add stops, or ask for a round trip of the length you want. See the climbs, and pass it on as a QR code |
| Drive a motorhome or a truck under a low bridge | Pick truck and give its height, width, length and weight. Calculated routes keep clear of what it does not fit |
| Drive where there is no signal | Download the region before you go. Routes, the check of your route, the search and the map then work with no network |
| Know if your plate may drive downtown today | Type the plate, which never leaves the phone. In the cities whose rules it knows, the app warns you, and can go around the zone or keep your line |
| Hear directions in a voice you like | Record your own, or add a voice pack made by someone else |

## How it treats your route

- **Your line stays as you drew it.** It reads GPX, TCX, GeoJSON and TomTom ITN files, and KML
  or KMZ from Google My Maps.
- **It is checked against the map first.** Places with no road, one-way streets taken the wrong
  way, and streets closed to cars at this hour, such as an avenue given to walkers on Sundays,
  are listed one by one. You choose what is recalculated and what stays. The one
  exception is a part where cars may not go: that has to change before the start, when there is
  a way around.
- **Off the line, you are led back.** The app shows how far you are, gives you the way back with
  turns and voice, and carries on from there.
- **Nothing leaves the phone unasked.** The privacy page says where each kind of data goes and
  has a switch for it.
- **It keeps working with no signal.** A route opened once can be driven with no network. With its
  region downloaded, the app also finds the way back to the line and calculates new routes on
  the phone.

## Features

**Driving.** Voice guidance in stages, a turn banner, a 3D or 2D map, a close view of a hard
junction in the banner and on the map, speed and the limit of the road (signed, or estimated for the country and marked so),
a warning speed you choose, speed cameras told when you are over the limit, or always if you prefer, arrival time, an earlier warning at a turn you
missed on an earlier trip, pause and continue, guidance
with the screen off and in the notification, a demo drive. Commands by voice after a tap on the
microphone. Set to follow the daylight, the map also goes dark in a long tunnel. A trip that saves the battery is drawn dark. Street names are left to a voice that can say them.

**Planning.** Draw by tapping the map: each leg follows the roads or goes straight by hand. Drag,
lock, reorder, undo, and open a saved plan again to change it. Cut a saved route in two, join two of them, or compare two on
one map: distance, crossings without a traffic light, tolls, climb. Climbs along the line, and the rain, fog, storm or strong wind you
meet on it if you leave now. Set a time
to leave, or start from an appointment in the calendar, if you allow it. With heavy rain or a storm expected as you pass, or an official flood warning, the
calculated route that floods much less goes first, and the others stay in the list. Compare other ways for one
leg of the drawing and keep the rest. Put routes in folders and drive them as the stages of a trip.

**The road ahead.** Lanes to take on calculated routes, limits that hold only at some hours, low
emission zones, with a switch to keep off them, places that flood, shown and told only while heavy rain or a storm is expected on your
way, or around you when you drive with no route, or an official flood warning holds there, the start of a lane for cars with several people, school zones, cameras near the route, low sun in your eyes, a preference for lit streets at
night, and a break suggested with rest places ahead. Each depends on what the open map knows
there. Mark a hole, a bump or a camera of your own with a tap and
be told the next time you pass. Each kind of alert has its own sound switch. Found a road closed? Mark it, and the way back to your line avoids it. Before you start,
ask for the tolls on the route: the sum covers those with a price on the map, and it says how many have none.
Near each toll the alert shows its price for a car, says it if you want, and, in small print, how old that price is on the map.
The price is wrong? Type what you paid, and yours is used from then on. With no route at all, the limit and
the name of the road still show, also with no network inside a downloaded region.

**On the car screen.** An Android Auto screen with the map, the next turn and your saved routes.
It is new and not yet tried in a car.

**Routes.** A library with a drawing of each line, search, sort, rename, share as the
file kept or as GPX, open from another app. Several files, or a file with several lines, come in at
once. A whole folder of files comes in with one choice.
Drive a route in reverse, and join it part way when its start is far.
A route can sit on the home screen, and so can a widget with home, work and your last routes. Two quick settings tiles start
a drive or a recording. Trips you repeat are offered at their usual time, learned
on the phone. Other routes to choose from. Places along the way
(fuel, charging, food, parking) and parking near the destination. One tap makes a car park the end of
the trip, and another takes you to the next one when it is full. The last metres on foot are shown,
to the door when the map has it, and so is the way back to where you parked. Sample routes between
landmarks of eight cities in [`docs/samples`](docs/samples).

**No network.** Download a whole region and the phone calculates routes, checks the ones you
bring, puts stops in the best order, finds streets and places as you type, and draws the map.
Inside that region the route server is asked only when the phone finds no way. Brazil comes first, one
region for each state: tap yours on the map, or take the whole country. São Paulo is the largest, with
about 550 MB to download and 940 MB on the phone, less without its map. A route is calculated offline only when one
region holds all of it, so a trip across a state border still needs the network. Regions download on Wi-Fi
unless you say otherwise, go on from where they stopped, and are updated by themselves on Wi-Fi. In other places, keep the map along
a route or of the area on screen.

**Help inside the app.** "How to use" in the menu explains each feature in a few steps. Search it by what
you want to do, and a button takes you to the setting it talks about.

**Places.** Search by name or address. Coordinates typed as decimal degrees, as degrees, minutes
and seconds, as a plus code or as a map link, from a `geo:` link, or pressed on the map. A name with
a typing mistake is still found. Opening hours are shown, with a warning when the place will be
closed as you arrive. A destination on a street you avoid is asked about, for that trip only. The
list of places to avoid can be shared as a file.

**Your car.** A vehicle on the map in several shapes and colors. Keep more than one vehicle, each with its own size, fuel and
consumption, and switch before a trip. The last months of driving in numbers. What the trip costs can be split between the people in the car. If you run your own
[Traccar](https://www.traccar.org) server, the app shows where the car is and takes you there. A question mark beside it explains how to set it up.

**Yours to set.** Every feature has its switch, in one menu in groups. English, Brazilian
Portuguese, Spanish and Simplified Chinese ship together. Choices and routes go into one backup
file, which you keep where you like or on your own Nextcloud or other WebDAV server. Or pick a folder,
and the app keeps the last five copies there by itself. They can be encrypted: a recovery code, shown once, opens them on
another phone. A page about privacy lists what leaves the phone, with a switch for each, and erases what is kept: one place, one trip, all your routes or everything. A short tour on the first start, shown again from the menu, and a demo
trip drives a sample route with the voice on.

## Status

Early development, no app release yet: build it from source (see [Build](#build)). In progress:
rules for license plate restrictions by city, red light and average speed data, wider coverage
of the color-blind option, more regions to download. An iPhone
app is being built: it opens, keeps and drives a drawn route, and finds places and routes to them.
Not there yet: live traffic.

Open work is tracked in [issues](https://github.com/drawnway/drawnway/issues), and questions are
welcome in [discussions](https://github.com/drawnway/drawnway/discussions).

## Technology

- **A pure Rust core.** It does no I/O, reads no clock and starts no threads. The platform
  feeds it positions and answers, and it returns what happened and what to do next. The same
  drive replayed twice gives the same result, on a phone or in a test. The iPhone app sits on
  the same core.
- **A thin shell.** The app (Kotlin and Jetpack Compose on Android, Swift and SwiftUI on the
  iPhone) draws the screens and does the I/O the core asks for.
- **Mature open engines.** [MapLibre](https://maplibre.org) renders the map.
  [Valhalla](https://github.com/valhalla/valhalla) computes routes when you do not bring one, on
  the phone with [Valhalla Mobile](https://github.com/Rallista/valhalla-mobile) or on a public
  server, with the same answers.
  Map data is [OpenStreetMap](https://www.openstreetmap.org).
- **Free public services, used politely.** Map tiles from [OpenFreeMap](https://openfreemap.org),
  routes from the [FOSSGIS](https://www.fossgis.de) Valhalla server, search from
  [Photon](https://photon.komoot.io), places from Overpass, the forecast from
  [Open-Meteo](https://open-meteo.com), official weather warnings from the
  [National Weather Service](https://www.weather.gov) and
  [INMET](https://portal.inmet.gov.br). Requests are made only when you ask or allow it,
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
| [`dw-backup`](core/crates/dw-backup) | The archive of a backup, the same on both phones, with every size in it bounded |
| [`dw-app`](core/crates/dw-app) | The app as one pure function: inputs in, events and effects out, with the speech queue |
| [`dw-ffi`](core/crates/dw-ffi) | The one interface the apps call, exported to Kotlin with [UniFFI](https://mozilla.github.io/uniffi-rs/) |

## Community

Drawnway is built in the open and wants help: a translation, a voice pack
([how](docs/voice-packs.md)), camera data for your country, a default speed limit that is wrong
([table](docs/default-speed-limits.md)), a [road test](docs/road-test.md), a bug, a feature. AI-assisted contributions are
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
that sees map requests: change the `privacy_row_map` text in each language to name yours, and
follow its terms for offline downloads in place of the limits below.

Offline areas are downloaded from the same server, under the
[OpenFreeMap terms](https://openfreemap.org/tos/): each download is started by the person using
the app, is refused above 3,000 tiles, and runs alone, with a pause before the next one. The
50 MB limit is counted where the bytes are read: MapLibre makes its requests through a client
of the app that refuses the next request, and stops reading an answer, once a download has read
50 MB. What the system took off the wire before the app read it, a few kilobytes per
connection, is outside that count. If you point the app at another server, check its terms and adjust the limits in
`OfflineMaps.kt`.

Whole regions come from [`drawnway/roadside-data`](https://github.com/drawnway/roadside-data),
which has the scripts that build them. A tile inside a downloaded region is read from the phone
and not asked of the server. To host your own, change `REGION_LIST_URL` and `REGION_FILES_URL` in
`apps/android/app/build.gradle.kts`.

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
| Map tiles | [OpenFreeMap](https://openfreemap.org) © [OpenMapTiles](https://www.openmaptiles.org). In a downloaded region, made with [Planetiler](https://github.com/onthegomap/planetiler) in the OpenMapTiles schema |
| Default speeds in a downloaded region | [OpenStreetMapSpeeds](https://github.com/OpenStreetMapSpeeds/schema), MIT |

The name Drawnway and its logo identify this project. Forks are welcome under the license;
please use a different name and logo for a modified app you distribute.

## Credits

Drawnway is written from scratch. See [AUTHORS.md](AUTHORS.md) for credits.
