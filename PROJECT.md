# Drawnway

Turn-by-turn navigation that follows the exact route you drew on a map. No rerouting through
side streets the app thinks are faster: the line you drew is the route.

Status: planning. Nothing built yet. GitHub organization: https://github.com/drawnway

## Direction change (2026-12-19): Drawnway 2

The audits below led to a decision: the OsmAnd fork becomes the legacy app (bug fixes only) and
the product is redesigned as a new app with a Rust core, MapLibre and Valhalla. The design and
the product backlog live in [`product/`](product/): start with `product/VISION.md`, then
`product/ARCHITECTURE.md` and `product/BACKLOG.md`. The rest of this file describes the fork.

## Problem

People who know their city draw routes on purpose: wider avenues, fewer hard intersections,
areas they prefer to avoid. Mainstream navigation apps throw that away.

- Waze cannot import a route file, takes a single stop, and its deep link accepts one destination.
  It is closed source and has no public API to drive it.
- Google Maps recalculates between every waypoint. Tested in December 2026 with up to 9 waypoints
  anchored on the drawn turns, kept 150 m away from junctions and shifted to the correct
  carriageway: it still cut through small side streets on several stretches. Every waypoint also
  becomes a "stop" with an arrival prompt in the mobile app.
- Google My Maps lets you draw the route, but the mobile apps only show it, they do not navigate it.

## Goal

An Android app that:

1. Imports a route drawn in Google My Maps (KML export) or any GPX track.
2. Navigates it turn by turn with voice, following the drawn line exactly.
3. When the driver leaves the line, guides them back to it instead of computing a new route.
4. Feels like a modern consumer navigation app: one large next-turn banner, speed, ETA, a clean
   map, and a short list of saved routes on the home screen.

First milestone: five real routes in São Paulo replayed on the Android emulator with Brazilian
Portuguese voice guidance that never leaves the drawn line. Final milestone for this phase:
the same on the maintainer's own Android phone, driving.

## Requirements

- **Exact route following.** Guidance and turn prompts come from the imported line, not from a
  new route calculation. Off-route means "return to the line".
- **GPS accuracy.** Position snapped to the line when close enough, no false off-route alerts on
  parallel streets or under overpasses. Measure it on the real routes.
- **Internationalization from day one.** All user-facing text in string resources. Brazilian
  Portuguese and English first. Voice through the platform text-to-speech so every installed
  language works.
- **Satellite view** as an optional map layer.
- **Offline maps** for the region, so guidance works without signal.
- **Route library.** Import once, keep a list of saved routes, start any of them in one tap.
- **Free and open source.** No paid tier, no ads, no tracking.

Non-goals for now: live traffic, police and hazard reports (no open data source), iOS (Apple only
allows a free self-built app to run for 7 days; revisit later), publishing to app stores.

## Base: OsmAnd (Android)

Decision made in December 2026 after comparing OsmAnd, CoMaps, Organic Maps and Ferrostar.

- Repo: https://github.com/osmandapp/OsmAnd (Android app in Java, native core in C++)
- Why OsmAnd: it already navigates along an imported GPX track with voice guidance, has satellite
  layers, offline maps, search and Brazilian Portuguese. The hard parts exist. Drawnway's work is
  the import flow, the route library and a new navigation interface on top.
- Why not CoMaps or Organic Maps: no navigation along an imported track (CoMaps issue #251, only an
  Android prototype in an unmerged PR) and no satellite imagery by design.
- Why not Ferrostar: a navigation SDK, not an app. It has no GPX import and would mean building
  maps, search and offline data from scratch.

### Constraints that come with the base

- **License.** OsmAnd is GPL-3.0, so Drawnway is GPL-3.0 too. Check the exact license files in the
  repo (some resources have their own terms) during the audit.
- **Trademark.** "OsmAnd" and its logo are the upstream's marks. Drawnway uses its own name, icon
  and Android `applicationId`, and credits OsmAnd clearly in the README and about screen.
- **Map data.** OpenStreetMap data is ODbL: keep the attribution visible.
- **Satellite tiles.** Check the terms of each imagery source before shipping it as a default.
- **Hard fork (decided 2026-12-19).** Drawnway does not track OsmAnd. Modules, packages and
  every visible name become Drawnway (the local backlog, section H). Useful upstream fixes are ported
  one by one. The repo is standalone on GitHub, not a GitHub fork. LICENSE and the credit
  sections keep the OsmAnd name, as the GPL requires.

## Upstream audit (2026-12-19, OsmAnd `41657b0a7c`)

Read-only review, nothing built or run yet.

- **Security: no malicious indicators.** No ads, Firebase or Crashlytics. OsmAnd's own analytics
  and crash reports are opt-in. Risks to manage:
  - The prebuilt native core comes from `builder.osmand.net` as an unpinned `master-snapshot`
    without checksum verification. Pin a version and record its hash once a build works.
  - The world basemap and region files are downloaded at build time without checksums.
  - The Gradle wrapper has no `distributionSha256Sum`. Add one.
  - Do not set `ANDROID_NDK`, or `old-ndk-build.sh` runs scripts from sibling repos.
  - `OsmAnd-resources`, which the build requires, has not been audited yet.
- **Licensing changes the plan.** OsmAnd's `LICENSE` puts the UI/UX work in `OsmAnd/res`
  (layouts, icons) under CC-BY-NC-ND 4.0, and the voice files are proprietary. Code is GPLv3.
  - Drawnway's new screens must use their own resources (Compose, new icons), not copies or edits of
    OsmAnd layouts.
  - Before any public release, ask OsmAnd for written clarification on shipping a redesigned fork.
  - Voice uses the system text-to-speech through `pt-br_tts.js`, so no proprietary recorded voices
    are needed.
- **Build path.**
  - Use the `androidFullLegacyArm64Debug` flavor with JDK 17, Gradle 8.11.1, AGP 8.10.1 and
    compileSdk 36. The `legacy` core is a prebuilt jar, so no C++ compile is needed.
  - `OsmAnd-resources` must sit next to the app repo (`build/android` and `build/resources`).
  - Rebranding drops OsmAnd's developer-build unlock (the app name must contain `~`), which brings
    back the 7-map download limit. Patch it.
- **Track navigation.**
  - Entry point: `MapActions.setGPXRouteParams`. A raw GPX follows the "points as route" path in
    `GpxRouteHelper.calculateGpxRoute`, which infers turns from the geometry.
  - Off-route handling: `RoutingHelper.setCurrentLocation`, with a deviation threshold of about
    120 m by default.
  - Recalculation can be disabled with `DISABLE_OFFROUTE_RECALC`. Voice prompts come from
    `VoiceRouter`.
- **UI.**
  - The app is built from XML views (1130 layouts); Compose is already enabled.
  - Cleanest isolation: a new Compose module with its own launcher activity (home screen and route
    library) that starts `MapActivity` with the track.
  - Add a Compose overlay for the navigation banner, built from `RoutingHelper` data, and hide the
    stock widgets.
- **pt-BR:** about 99% of the UI strings are translated, and the TTS script for pt-BR exists.

## Plan

### Phase 0: groundwork
- [x] Install Android Studio and the Android SDK on the Mac
- [x] Read-only security audit of the OsmAnd repo before any build (scripts, Gradle plugins,
      downloaded binaries, native libraries)
- [x] Read-only check of OsmAnd-resources: data only (voice scripts, styles, icons, fonts); the
      Android build copies from it and runs none of its scripts
- [x] Build the unmodified app (`androidFullLegacyArm64Debug`): passed on 2026-12-19
- [x] Measure the build: first run 9 min 2 s on an M-series Mac with JDK 17 (downloads Gradle,
      dependencies, the prebuilt core and basemap); debug APK is 149 MB
- [ ] Create an Android emulator (arm64 system image) and install the stock build on it
- [ ] Fork into the `drawnway` organization, keep `upstream` for fetch only

### Phase 1: prove the core on the emulator
Development happens on the Mac first. The emulator can replay a GPX or KML file as a moving GPS
position (Extended controls, Location, Routes), which is enough to test guidance on the real routes.
- [ ] Import the five test routes (GPX) into the stock build and replay each one in the emulator
      with "follow track"
- [ ] Record where guidance is wrong: missing or late prompts, wrong street names, false off-route,
      rerouting away from the line
- [ ] Find the settings and code paths that control track following and off-route behavior

### Phase 2: make it Drawnway
- [ ] Rebrand: name, icon, `applicationId`, about screen with OsmAnd credit
- [ ] Home screen: saved routes list, "Start" in one tap
- [ ] Import: open KML from My Maps (one route per layer) and GPX from the share sheet
- [ ] Navigation screen redesign: large next-turn banner, street name, distance, speed, ETA,
      minimal controls, night mode
- [ ] Off-route: always guide back to the drawn line
- [ ] pt-BR and English strings, voice through system TTS

### Phase 3: real phone, real drives (last)
- [ ] Install on the maintainer's Android phone over USB (developer options, USB debugging)
- [ ] Drive the five routes and tune GPS accuracy: parallel streets, overpasses, signal loss
- [ ] Battery and performance on a long drive
- [ ] Release builds signed by the project, published on GitHub Releases (and later F-Droid)

### Technical backlog
The fork's technical work (Java 25 toolchain, code quality, navigation performance, upstream
issues, CI, branding) lives in a local backlog kept by the maintainers, outside both repos. It is done
before Phase 2. Community files (README, CONTRIBUTING, SECURITY, templates) live there too.
- [x] Publish `drawnway/drawnway-android` as a standalone repo (`main` from upstream `41657b0a7c`)
- [x] Merge the community files and `BACKLOG.md` into `main` (PR drawnway/drawnway-android#1)
- [x] GitHub settings: private vulnerability reporting, Dependabot, secret scanning, CodeQL,
      branch ruleset with signed commits, Discussions
- [ ] CodeRabbit on the fork; Greptile once the repo has 50 stars

## Open questions

- Does OsmAnd's track following produce good turn prompts from a dense drawn line (700 to 800
  points per route), or does it need the line matched to the road network first?
- How much of the current navigation UI can be replaced without forking deep internals?
- App store presence later: F-Droid only, or Google Play too?

## Working notes

- App code: `android/` (OsmAnd clone, `upstream` push disabled) and `resources/`
  (OsmAnd-resources) sit side by side inside this folder, as the build requires. Both are their own
  git repos and are ignored here. Build command, from `android/`:
  `JAVA_HOME=<jdk17> ./gradlew --no-daemon -Dorg.gradle.jvmargs=-Xmx4g assembleAndroidFullLegacyArm64Debug`
  with `ANDROID_NDK` unset and `local.properties` pointing at the SDK.

- Personal material (real routes, street lists, home location) lives in `private/`, which is
  ignored by git. Never commit it: the repo will be public.
- `private/kml2gpx.py` converts a My Maps KML export into one GPX per layer.
