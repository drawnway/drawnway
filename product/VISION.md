# Drawnway 2: vision

Status: design, 2026-12-19. Supersedes the OsmAnd fork as the product. The fork stays as the
legacy app until milestone M2 replaces it.

## One sentence

A navigation app as simple as Waze, that follows the route you drew, has no ads, works in any
country, and whose brain is an open Rust library anyone can reuse.

## Who it is for

- Drivers who plan a route in advance (My Maps, a GPX from a friend, a scenic road) and want to be
  guided along exactly that line.
- Drivers who want Waze's live alerts and traffic without ads, tracking or an account.
- Developers who need a navigation engine: the core is a library with Kotlin and Swift bindings.

## Principles

1. **The line you drew is the route.** In drawn-route mode the app never reroutes. It warns you
   and guides you back to the line.
2. **International by default.** Every feature works in any country, on by default, with one
   switch to turn it off. Country rules come from data that covers every country. Launch
   languages: English, Brazilian Portuguese, Spanish, Simplified Chinese.
3. **Glanceable and one tap.** While moving: big targets, one primary action, prompts that
   dismiss themselves, voice first.
4. **Private by default.** No account needed. Nothing leaves the phone unless a feature needs it,
   and sharing your speed or reports is opt-in and anonymous.
5. **Offline first.** The app works with our server down. Live data improves the drive but is
   never required to finish it.
6. **Decoupled and editable.** All logic is in a pure Rust core. Screens render view models.
   Providers (routing, traffic, incidents, geocoding) sit behind adapters and can be swapped.
7. **Open.** Open source app, core and server. Voices, translations and map fixes come from the
   community. No ads, no selling data.

## Compared with Waze

| | Waze | Drawnway 2 |
|---|---|---|
| Ads | Yes | None |
| Source | Closed | Open, server self-hostable |
| Custom routes | No | Drawn routes (GPX, KML), route library |
| Rerouting | Always automatic | Never, ask or automatic, per the user |
| Offline | No | Offline maps and routing (M5), server optional |
| Account | Expected | Optional |
| Location sharing | Default | Opt-in, anonymous, rotating ids |
| Voices | Fixed list, record your own | Community packs without code, record your own |
| Reuse | Product only | Core is an SDK for Android and iOS |

Kept from Waze because it works: one-tap reporting, "still there?" confirmation, traffic-colored
route, big turn banner, speed and limit badges, faster-route prompt with a countdown, per-type
alert switches, a less-chatty voice mode, about one page of settings.

## Scope by milestone

| | Goal |
|---|---|
| M0 Foundations | The stack builds: Rust core, bridge, Compose app with a map, CI |
| M1 Drawn route | Import a route, follow it with voice, off-route guidance. Replaces the fork for daily use |
| M2 Driving essentials | Search, free navigation, alternatives, speed limit and camera alerts, four languages, terms |
| M3 Live | Traffic on the route, faster-route prompt, incident reports and confirmations |
| M4 Car and voice | Android Auto, voice packs and recorder, share ETA, planned drives |
| M5 Offline | Offline map packs and on-device routing |
| M6 Scale | Crowdsourced traffic, iOS, optional accounts |

## Non-goals

- Ads, sponsored pins, selling or brokering data.
- Gamification (points, levels, moods) and social feeds. Friends on the map is not planned.
- Carpooling, fuel price reporting, map chat.
- A general map app (hiking, cycling, public transport, map editing). Motor vehicles first.
- A map editor. Map fixes go to OpenStreetMap; the app links to it.
- An AI assistant. Voice input for reporting comes later and stays on device when possible.
- Reusing OsmAnd code, formats or servers.
- Emergency or roadside assistance services. The app is not an emergency tool.
- Hardware beacons for tunnels. Dead reckoning covers GPS loss.
- Fuel prices. Stations are listed, prices are not collected.
- Dynamic (wallpaper) colors. Driving colors are fixed for contrast.

## Success measures

| Measure | Target |
|---|---|
| Start a saved drawn route | 2 taps |
| Start navigation to a searched place | 3 taps |
| Report an incident while driving | 2 taps |
| Reroutes in drawn-route mode | 0 |
| Cold start to map | under 2 s on a mid-range phone |
| Core logic covered by replay and unit tests without an emulator | all of it |
| Main-thread work per GPS fix | under 4 ms |
| Features usable with the server down | navigation, static alerts, voice, drawn routes |

## Names

- Product: Drawnway.
- Core library: `drawnway-core`, crates prefixed `dw-`.
- Server: `drawnway-server`.
- Legacy fork: `drawnway-android` repository, renamed `drawnway-legacy` when M2 ships.
