# Drawnway 2: UX specification

Status: draft 1, 2026-12-19. Scope: Android first (Kotlin, Jetpack Compose, Material 3), iOS later.
Source of truth for screens, flows, the driving HUD, design tokens, components, settings,
accessibility, Android Auto and the UX acceptance checklist. Backlog stories cite the section ids
here (for example `UX.4.3`).

Architecture rule that shapes every section: all logic lives in the Rust core (`dw-app`). The core
emits one view model (VM) per screen. Compose renders it and sends inputs back. Kotlin never
decides anything such as "is this alert shown", "is the keyboard locked", "what does the banner
say" or "which unit". So each screen below is specified as VM fields plus user inputs.

Sources are listed in section 11. Claims are marked **[verified]** (read on the page during this
work), **[search]** (seen in a search snippet, page not opened) or **[unverified]** (my knowledge
or a decision that needs a check). Anything not marked is a Drawnway design decision.

---

## 0. Product frame

| Item | Decision |
|---|---|
| Job | Get a driver from A to B, or along a line they drew, with the least attention taken from the road |
| Mode (impeccable) | Operate: scanability, native expectations and the real usage scene outrank expression. Brand lives in details |
| Scene | A phone in a mount, glanced at for under 2 seconds, in bright sun or at night, often one-handed, often with the engine noise up |
| Second scene | Parked at home or in a car park: search, import a route, change settings. Here density and text entry are allowed |
| Platform | Android 8.0 and up is the floor to decide in ARCH docs. UX assumes edge-to-edge, predictive back, per-app language (API 33, fallback via AppCompat) |
| Unique truth | The user's own drawn line is a first-class destination. No neighboring app treats it that way, so the UI has a "line" language (green line, "back to route", join and rejoin points) next to the usual "route" language |
| Anti-goals | No ads, no account wall, no social feed, no gamification, no user-arranged widget panels, no dynamic color on the HUD |

Two states drive most rules. The core owns them and publishes `driving: bool` in every VM.

| State | Enter | Leave | Effects |
|---|---|---|---|
| Driving | speed at or above 8 km/h for 3 s while navigating or in free drive | speed under 3 km/h for 10 s | Keyboard locked, long lists and settings hidden, only glanceable UI, all targets 56dp or more |
| Parked | not Driving | n/a | Full UI allowed, 48dp targets, text entry allowed |

Thresholds are starting values, to be tuned in replay tests (`dw-sim`).

---

## 1. Design principles for a driving app

Grounding: Google's Android for Cars guidance on limiting distraction **[verified]**
(limit information per screen, show only essential driving content, keep task flows short, offer
shortcuts, minimize input, use defaults and voice), the Car App Library task limit of 5 steps
**[verified]**, in-context alerts with a timer and at most 2 actions, 10 seconds recommended
**[verified]**, the 48dp touch target guidance **[verified]**, and the NHTSA visual-manual
guidelines of at most 2 seconds per glance and 12 seconds total task time **[search]**
(non-binding, dated 2013, re-check the current text before quoting in store copy).
Material 3 governs structure and theming on every phone screen.

| # | Principle | Rule it implies | Measured by |
|---|---|---|---|
| P1 | Glance, do not read | Any HUD state is understood in one glance of 2 s or less. Banner shows at most 3 text items (distance, street, one modifier). Alert titles are 24 characters or fewer in English and never wrap past 2 lines in any launch language | Glance test with a stopwatch on 10 recorded drives; 90 percent understood within 2 s |
| P2 | The 12-second task | No task that can be done while Driving takes more than 12 s total or more than 5 steps. Everything longer is Parked-only | Step counter in each flow (section 3) |
| P3 | Voice first, eyes second | Every visual alert has a spoken or sound equivalent that carries the full meaning. Every voice prompt has a visual twin. Mute is one tap | Replay with screen off: all critical events audible |
| P4 | One primary action per screen | One filled button per screen or card, at least 64dp tall while Driving. Secondary actions are tonal or text and never next to a destructive action | Visual review, checklist UX-A-07 |
| P5 | No typing while moving | Keyboard, text fields and free-form forms are disabled when `driving`. Voice and recents replace them. A passenger override exists (one confirmation per drive) | Unit test on the VM: `search.keyboard_enabled == !driving` unless override |
| P6 | Safe default, auto-dismiss, countdown | Every transient element shows a visible countdown (ring plus seconds) and its timeout takes the safe default (no vote, decline, keep current route). No modal dialog opens while Driving | Timer table in section 4.9 |
| P7 | Calm by default | At most 2 alert chips and 1 card at once. The core queues by priority. Same alert never repeats within its cooldown. "Less chatty" voice mode exists | Replay of the 5 test routes: alerts per km under budget (section 10) |
| P8 | Same place every time | HUD regions are fixed. No user-arranged panels. Controls never move or reorder while a drive is running. Muscle memory beats flexibility | Layout snapshot tests across states |
| P9 | Color is never alone | Every state carries shape, icon, pattern or text in addition to color. Tested with deuteranopia, protanopia and tritanopia simulation | Checklist UX-A-12 |
| P10 | Reversible and honest | Reports can be cancelled during the countdown. Ending a route needs a confirm. A drawn line is never rerouted without consent. Uncertain data is labeled (estimated limit, weak GPS, offline) instead of hidden | Flow tests for each |

Platform conventions kept (impeccable Android rules): Material 3 components and theming, system
Back and predictive back always work, edge-to-edge with window insets, `sp` for all text, Material
motion patterns, a real dark scheme.

---

## 2. Screen map and navigation graph

### 2.1 Graph

```
COLD START (system SplashScreen API, no custom splash activity)
  |
  +-- first run or terms version changed
  |     v
  |   [O1 Language] -> [O2 Safety and terms] -> [O3 Permissions] --+
  |                                                                  |
  +-- terms current -------------------------------------------------+
                                                                     v
                                                              [H Home]
        +----------------+------------+-------------+--------------+------------+
        |                |            |             |              |            |
        v                v            v             v              v            v
   [S Search]    [R Route library]  [I Import]  [Gear: Settings] [Place sheet]  (Share sheet in)
        |                |            |             |
        +------> [P Route preview] <--+             +-> Sound and voice -> [V Voice packs]
                       |                            +-> Alerts, Navigation, Map
                       | Start                      +-> Languages and units
                       v                            +-> Privacy
               [D Drive HUD] <----------------------+-> Routes and offline data
                 |  |  |  |                         +-> About and legal -> [L Legal pages]
                 |  |  |  +-> [T Trip sheet] (ETA bar tap) -> [E End route confirm]
                 |  |  +----> [RS Report sheet] -> countdown -> sent
                 |  +-------> [AC Alert card] (still there?, speed camera, incident)
                 +----------> [FR Faster-route prompt]
                 |
                 +-- arrive -> [A Arrival] -> [H Home]
```

### 2.2 Screen list

| Id | Screen | Kind | Parked only | Android Auto mapping (section 9) |
|---|---|---|---|---|
| O1 | Language | Full screen, first run | Yes | none |
| O2 | Safety and terms (clickwrap) | Full screen | Yes | MessageTemplate "finish setup on phone" |
| O3 | Permissions | Full screen | Yes | MessageTemplate |
| H | Home | Map plus bottom sheet | No (reduced when Driving) | MapWithContentTemplate + List or Grid |
| S | Search | Full screen over map | Typing is Parked only | SearchTemplate |
| R | Route library | Full screen list | Yes | ListTemplate (recent routes only) |
| I | Import sheet | Bottom sheet over Home | Yes | none |
| P | Route preview | Map plus bottom card | No | MapWithContentTemplate + Pane or List |
| D | Drive HUD | Full screen map plus overlays | No | NavigationTemplate |
| T | Trip sheet | Bottom sheet on HUD | No | NavigationTemplate action strip |
| E | End route confirm | Bottom sheet on HUD | No | Alert or MessageTemplate |
| RS | Report sheet | Bottom sheet on HUD | No | GridTemplate, then back to NavigationTemplate |
| AC | Alert card | Card on HUD | No | Alert (2 actions, timed) |
| FR | Faster-route prompt | Card on HUD | No | Alert (2 actions, timed) |
| A | Arrival | Card on HUD, then Home | No | NavigationTemplate message state |
| ST | Settings (root and 8 children) | Full screen list | Yes | none (phone only) |
| V | Voice packs | Full screen list | Yes | none |
| L | About and legal | Full screen list and pages | Yes | none |

### 2.3 Navigation rules

| Rule | Decision |
|---|---|
| Top-level navigation | No bottom navigation bar. The app has one primary destination (the map). Routes and Settings are reached from Home. A bar would cost map height and add taps. On expanded width (tablet, foldable) Home becomes a two-pane layout: side sheet 360dp plus map |
| System Back on Home | Collapses the sheet, then exits |
| System Back on Drive HUD | Opens the End route confirm (E). Never exits silently. Home button leaves the app, navigation continues under the foreground service with an ongoing notification, and returning restores the HUD |
| Predictive back | Enabled on all screens except D (D handles it as above) |
| Deep links | `geo:`, `google.navigation:` and `https://drawnway.app/...` (domain is a placeholder) open Preview. File intents (`.gpx`, `.kml`) open Import. Required for Android Auto and voice assistants **[verified]** (the library requires handling navigation intents, quality item NF-6) |
| Process death | The core persists state. After a restart in the middle of a drive the app resumes the HUD with the same route within 2 s of the first location fix |
| Edge-to-edge | All screens draw behind system bars with insets. Gesture handle zone (bottom 24dp) holds no targets |

---

## 3. Core flows

Tap = one deliberate touch. Typing, scrolling and swiping are not taps. Voice replaces typing.
"Target" is the minimum touch target while Driving, and 48dp when Parked.

### 3.1 Flow table

| Flow | Max taps | Steps | Targets | Failure path |
|---|---|---|---|---|
| F1 Start navigation to a searched place | 3 | Tap Search field (1), type or speak, tap result (2), tap Start on the preview (3) | Search field 56dp, result row 64dp, Start 64dp | No results: "No match" row with "Try another words" hint, no dead end. No network: offline message, offers saved places |
| F2 Start navigation to Home, Work or a recent | 2 | Tap chip (1), tap Start (2) | Chip 56dp, Start 64dp | Home not set: tap opens a one-time "Set Home" search, then continues |
| F3 Start a saved drawn route | 2 | Tap a route card in the Home row (1), tap Start (2) | Card 88dp tall, Start 64dp | Far from the line: Start becomes "Go to start" or "Join nearest point", pre-selected by distance, same 2 taps |
| F4 Import a GPX or KML from another app | 2 in Drawnway | In the other app: Share or Open with, choose Drawnway. In Drawnway: Import sheet shows the line on the map, tap Save (1) or Save and start (1) | Buttons 56dp | Invalid file: message "This file has no route" with the reason (no track points, too large, not GPX or KML). Multiple layers: list with all checked |
| F5 Report an incident while driving | 2 | Tap Report (1), tap a category (2), 5 s countdown then auto-send | Report 64dp, category tiles 96dp | Cancel during the countdown (56dp). No network: queued, silent retry, small "queued" mark in the trip sheet |
| F6 Confirm "still there?" | 1 | Alert card appears near a reported incident. Tap Yes or No. Timeout does nothing | Buttons 64dp tall, 50 percent width each | Ignore it: auto-dismiss after 10 s with no vote |
| F7 Accept a faster route | 1 or 0 | Prompt shows "Take it" with a countdown ring. Tap Take it (1). Timeout declines under policy Ask, accepts under policy Automatic | Buttons 64dp | Declined routes are not offered again for 5 min unless saving grows by 50 percent |
| F8 Mute | 1 | Tap the Mute button. Long press (0.6 s) opens the 3-mode picker | 56dp | Unmute needs the same 1 tap. A toast confirms for 2 s |
| F9 End route | 2 | Tap Exit on the ETA bar or press Back (1), tap "End route" (2). Sheet auto-closes after 8 s and keeps the route | 56dp and 64dp | Accidental open: ignore it, nothing changes |
| F10 Rejoin a drawn line after leaving it | 0 or 1 | Banner guides back. Optional tap on "Re-route to the line" when policy is Ask | 64dp | Never auto-reroutes under policy Never |
| F11 Change language | 3 | Home gear (1), Languages and units (2), pick language (3). Applies without restart of the core, Activity recreates | 48dp rows | n/a |

### 3.2 Flow detail: F1 start navigation to a searched place

| Step | Screen | VM fields in play | Input | Next |
|---|---|---|---|---|
| 1 | Home | `home.search_hint`, `home.chips[]`, `home.routes[]` | `Tap(search_field)` | Search opens, keyboard up if not driving |
| 2 | Search | `search.query`, `search.results[]`, `search.recents[]`, `search.keyboard_enabled` | `Type(text)` or `Voice()` | Results update at 150 ms debounce |
| 3 | Search | same | `Tap(result_id)` | Preview opens, best route auto-selected |
| 4 | Preview | `preview.options[]`, `preview.selected`, `preview.start_label` | `Tap(start)` | HUD opens, voice says the first instruction |

Time budget when parked: under 8 s for a typed 4 character query, measured from first tap to HUD.

### 3.3 Flow detail: F3 start a drawn route

| Step | Screen | Notes |
|---|---|---|
| 1 | Home | Sheet row "My routes": `RouteCard` x N, horizontal scroll, newest first, pinned first. Each card shows name, length, a 96 by 56dp line thumbnail, last used |
| 2 | Preview | Shows the line in route green. Below: length, estimated time at typical speed, and the join mode segmented control: "Join nearest point" or "Go to start". Pre-selected: join if the user is within 250 m of the line, else go to start. Start button 64dp |
| 3 | HUD | Banner shows the first maneuver derived from the line. Off-line behavior follows section 4.8 |

### 3.4 Flow detail: F4 import from another app

| Entry | How |
|---|---|
| Share sheet | `ACTION_SEND` and `ACTION_SEND_MULTIPLE` with `application/gpx+xml`, `application/vnd.google-earth.kml+xml`, `application/octet-stream` and `text/xml` guarded by an extension sniff in the core |
| Open with | `ACTION_VIEW` on the same types, plus `content://` and `file://` through the storage access framework |
| In app | Home, Routes chip "Import", or Settings, Routes and offline data, Import. Uses the system picker, no storage permission |

Import sheet VM: `import.items[]` (name, kind, point count, length, bounds, checked), `import.can_save`,
`import.error`. Inputs: `ToggleItem(id)`, `Rename(id, text)` (Parked only), `Save`, `SaveAndStart`, `Cancel`.
Rule: nothing is uploaded. KML is converted in the core.

### 3.5 Flow detail: F5 report while driving

| Step | Element | Spec |
|---|---|---|
| 1 | Report button | 64dp, end side, above the ETA bar. Tap opens the ReportGrid sheet. The map stays visible above it |
| 2 | ReportGrid | 6 tiles in 2 columns by 3 rows, 96dp tall each: Traffic jam, Police, Accident, Hazard, Road closed, Speed camera. Sheet height about 336dp. Tap a tile. No scrolling |
| 3 | Countdown | Sheet shrinks to a 120dp bar: category icon, "Sending Police", 5 s ring, Cancel (56dp), and up to 3 optional subtype chips (56dp) such as "Visible", "Hidden" for Police. Chip tap is optional and counts as a third tap |
| 4 | Sent | Bar changes to "Sent. Thank you" for 1.5 s, haptic tick, then closes. Voice: short confirmation tone, no speech |

Edge cases: first report ever shows the Community guidelines card (LEGAL-06) once, as a single
extra tap "Agree and send". No location fix: tile disabled with the reason "Waiting for GPS". The
Report button is hidden when the master switch is off.

### 3.6 Flow detail: F6 and F7

| | F6 Still there? | F7 Faster route |
|---|---|---|
| Trigger | Within 150 m before an unconfirmed reported incident ahead on the route, speed 8 km/h or more | Core finds saving of 3 min or more and 10 percent or more of remaining time (defaults, tuned later), not on a drawn route in follow mode |
| Card text | "Police still there?" | "Faster route: saves 6 min" |
| Buttons | "Yes" (primary) and "No" (tonal), equal width | "Take it" (primary, with countdown ring) and "Keep current" (tonal) |
| Timeout | 10 s, no vote, card closes | 10 s. Policy Ask: decline. Policy Automatic: accept with an Undo toast for 10 s |
| Voice | "Police still there?" then the two answers can also be spoken ("yes", "no") in v2 | "Faster route found, saves 6 minutes" |
| Haptic | One short tick on appear | One short tick on appear |

---

## 4. Drive HUD specification

The HUD is the product. Reference device 360 by 800 dp portrait and 800 by 360 dp landscape.
All sizes in dp, text in sp. Insets (status bar, cutout, gesture bar) are added on top.

### 4.1 Layout regions, portrait

```
+--------------------------------------------+  y 0
| status bar inset                           |
| +----------------------------------------+ |
| | TURN BANNER  [icon 72]  300 m          | |  96 to 144 tall
| |                         Rua Augusta    | |
| +----------------------------------------+ |
| [LANE ROW  < ^ ^ > ]                       |  56 tall, only with lanes
| (then 12 next)                [ALERT CHIP] |  chip 40 tall | alerts 56 tall
|                               [ALERT CHIP] |
|                                            |
|              MAP (full bleed)              |
|                                            |
|                                  [recenter]|  56, only when panned
| [limit 64]                       [mute 56] |
| [speed 72]                     [REPORT 64] |
| +----------------------------------------+ |
| | traffic strip 12                       | |
| | [X 56]  14:32   18 min   9.4 km        | |  ETA bar 72 + inset
| +----------------------------------------+ |
+--------------------------------------------+  y 800
```

### 4.2 Regions table

| Region | Anchor | Size (dp) | Content and type | Interactive |
|---|---|---|---|---|
| TurnBanner | Top, 8 margin, below inset | Full width minus 16. Height 96 min, 144 max. Corner 20 | Maneuver icon 72 by 72 at the start. Distance `hud-distance` 40sp bold tabular. Street `hud-street` 22sp semibold, 2 lines max, end ellipsis | Tap repeats the last voice prompt (target is the whole card) |
| LaneRow | Attached under banner, same width | 56 tall. Lane icons 40 wide by 48 tall, 4 gap | Lane arrows, valid lanes full contrast, invalid lanes 40 percent. Shows when the next maneuver is within 800 m (1.5 km on highways) | No |
| NextChip | Under banner or lane row, start side, 8 gap | 40 tall, wrap content, min 96 wide | Icon 24 plus distance 18sp. Shows when the second maneuver is within 250 m of the first (500 m on highways) | No |
| AlertChipStack | Under banner, end side | Each 56 tall, wrap, 160 min and 240 max wide, 8 gap, 2 chips max | Severity shape plus type glyph 32 plus distance 20sp | No (passive). The matching AlertCard is the interactive one |
| SpeedLimitSign | Start side, above SpeedBadge | Vienna 64 circle. MUTCD 64 wide by 80 tall | Number `hud-limit` 28sp. Hidden if unknown. Dashed ring and "~" prefix if estimated | No |
| SpeedBadge | Start side, 16 above ETA bar, 8 below the sign | 72 circle, grows with font scale to 112 | Speed `hud-speed` 32sp tabular, unit 12sp below the number | No |
| Controls column | End side, 16 above ETA bar | Report 64, 12 gap, Mute 56, 12 gap, Recenter 56 | Icons 28, filled tonal for Mute and Recenter, filled primary for Report | Yes |
| TrafficStrip | Top edge of the ETA bar, full width | 12 tall, plus 16 glyph markers above segments of heavy or stopped | Whole route from your position to arrival. Progress flows start to end (mirrors in RTL) | No |
| EtaBar | Bottom, full width | 72 plus bottom inset. Corner 20 top | Exit button 56 at the start. Arrival time `hud-eta` 24sp bold. Remaining time and distance 18sp medium | Bar tap opens the Trip sheet. Exit opens E |
| OffRouteBanner | Replaces the TurnBanner in place | Same size as TurnBanner | Section 4.8 | Button inside |
| AlertCard | Docks above the ETA bar, full width minus 16 | 140 to 176 tall | Section 4.9 | Yes |

### 4.3 Landscape (800 by 360 dp, and any width of 600dp or more with height under 480dp)

| Region | Placement |
|---|---|
| Start panel | Column 320 wide on the start side, 8 margin. Holds TurnBanner (96 to 120 tall), LaneRow, NextChip. SpeedLimitSign and SpeedBadge sit at the bottom of this panel, side by side |
| Map | Fills the rest, camera offset so the puck sits at 40 percent from the start edge and 65 percent from the top |
| Controls column | End side, vertically centered: Report 64, Mute 56, Recenter 56 |
| EtaBar | Floating card, bottom, 360 wide, centered in the map area, 64 tall, corner 20. Traffic strip inside its top edge |
| AlertChipStack | Top of the map area, end side, 2 chips max |
| AlertCard | Bottom of the map area, 360 wide, above the ETA card, on the end side |

At window widths of 840dp or more (tablets) the start panel grows to 400.

### 4.4 What hides when

| Element | Shown | Hidden |
|---|---|---|
| LaneRow | Lanes known and maneuver within 800 m | No lane data, or font scale 1.6 or more with banner above 40 percent of the height |
| NextChip | Two maneuvers close together | Otherwise. Hidden at font scale 1.6 or more |
| SpeedLimitSign | Limit known or estimated and master switch on | Unknown. When the "show limit" setting is off |
| SpeedBadge | Always while navigating or free driving | Never hidden |
| AlertChip | Alert within its lead distance (core field `lead_m`) and until 100 m after | Master switch off, or the alert type switched off |
| TrafficStrip | Traffic data present and "traffic" on | No data. A thin neutral line is shown with "no traffic data" in the trip sheet |
| Report button | Master switch on and reports on | Off. Disabled (not hidden) with no GPS |
| Recenter | Map panned away from the puck | Auto recenter after 8 s without touch |
| Mute | Always | Never |
| Banner street name | Known | Unnamed roads show the road class ("Highway ramp") |
| Everything except banner, speed, ETA, mute | n/a | When the system shows a car-mode or picture-in-picture window under 240dp (PiP shows banner and speed only) |

### 4.5 Sizes while Driving

| Element | Target size (dp) |
|---|---|
| Any control | 56 minimum |
| Primary action (Report, Start, Take it, Yes) | 64 tall, 120 wide minimum |
| Gap between targets | 12 minimum while Driving, 8 while Parked |
| Text read in motion | 16sp minimum, HUD secondary 18sp |
| Icons read in motion | 24dp minimum for glyphs, 36dp for map markers and sign icons (matches the Android Auto SHOULD rule **[verified]**) |

The 56dp and 64dp driving sizes are Drawnway rules. Google's general guidance is 48dp
**[verified]**, which still applies Parked.

### 4.6 Day and night

| Rule | Decision |
|---|---|
| Source | `Auto` default: the core computes sunrise and sunset from location and date, offline, with a 15 min margin. User can force Light or Dark |
| Switch | Cross-fade 300 ms. Map style, HUD tokens and status bar icons change together |
| Night HUD | Banner `hud-surface` #16324A with `on-hud` #E8EEF5. No pure white, no pure black (BRAND rule) |
| Day HUD | Banner `hud-surface` #0F1B2D with `on-hud` #FFFFFF. A dark banner on a light map is the highest contrast and matches the brand tile |
| Signal banners | Warning and error banners use the same colors in both themes (section 5.3). They are the only elements that may be bright at night |
| Tunnels | Not auto-darkened in v1. Open question |

### 4.7 Behavior at font scale 200 percent

Rules, in order. The goal is that nothing clips and the map stays at least 40 percent of the height.

| Scale | HUD behavior |
|---|---|
| Up to 1.3 | As specified |
| 1.3 to 1.6 | Street name takes 2 lines. SpeedBadge grows with the text. ETA bar stays one row |
| 1.6 to 2.0 | Distance numeral caps at 64sp (documented exception: it is already large text and the voice carries the same information). All other text scales fully to 200 percent. LaneRow and NextChip hide. ETA bar becomes two rows (arrival and remaining time on top, distance below), 120 tall. Alert chips show glyph and distance only, the title moves to the card. AlertCard buttons stack vertically, each full width, 64 tall |
| Above 2.0 | Same as 2.0. Display size changes (density) are handled by dp, no special case |
| Always | `Modifier.semantics` carry the full text, so a hidden element is still readable by TalkBack through the banner announcement |

Verification: run the HUD at 1.0, 1.3, 1.6 and 2.0 in portrait and landscape and compare
screenshots against the layout table. `adb shell settings put system font_scale 2.0` flips it.

### 4.8 Off-route behavior for drawn routes

States are core decisions (`route.line_state`). UX defaults below are starting thresholds to tune in
replay tests. Deviation is measured against the GPS accuracy so a poor fix does not cause false alarms.

| State | Rule (default) | Banner | Sound and haptic |
|---|---|---|---|
| OnLine | Within max(25 m, 2 times GPS accuracy) | Normal TurnBanner | none |
| OffLine | Beyond that for 5 s | OffRouteBanner, amber #FBBF24 with navy text (10.35 to 1). Arrow 72dp pointing to the nearest rejoin point relative to heading. "Back to route" 22sp. Distance to the rejoin point 40sp | One short tone and one haptic tick, once. Voice: "Off the line. Rejoin in 300 meters" |
| Lost | Beyond 150 m for 10 s | OffRouteBanner, red #B91C1C with white text (6.47 to 1). Same arrow. Adds a 56dp button "Re-route to the line" | Tone plus voice once, repeats at most every 60 s |
| Rejoined | Back within the OnLine band for 3 s | Banner returns, 1.5 s toast "Back on route" | Soft tone |

Reroute policy for a drawn line comes from Settings (section 7): Never (banner only), Ask (the
button above), Automatic (the core computes a path to the nearest point and shows it as a dashed
connector). The line itself is never replaced. Off-line state is also expressed with text and an
arrow icon, not color alone.

### 4.9 Timers and transient elements

| Element | Duration | Timeout result | Countdown shown as |
|---|---|---|---|
| Report countdown | 5 s | Send | Ring on the status text plus seconds |
| Still there? card | 10 s | No vote | Ring around the card edge and a thin 4dp progress bar |
| Faster-route prompt | 10 s | Decline (Ask) or accept (Automatic) | Ring inside the primary button |
| Speed camera alert card | Until passed, max 10 s | Close | Distance counts down in the chip |
| End route confirm | 8 s | Close, keep route | Thin progress bar |
| Toasts (muted, rejoined, queued) | 2 s | Close | none |

Android Auto uses the same 10 s as its recommended alert duration **[verified]**.

### 4.10 One-handed reach (portrait, right hand, phone in a mount or in hand)

Reach zones are the usual thumb-zone model **[unverified]**, no research paper was opened. Default
controls side is the end side in every locale. A setting (Navigation, Advanced, "Controls side")
swaps it, because the best side depends on the driver seat and mount position, which the app cannot know.

| Zone | Screen area (360 by 800) | Use |
|---|---|---|
| Easy | Bottom 35 percent (y above 520), end half | Report, Mute, AlertCard buttons, Exit |
| Reachable | y 320 to 520 | Recenter, Trip sheet content |
| View only | Top 40 percent | TurnBanner (tap to repeat is a bonus, never required), LaneRow, chips |

All required actions live in the easy zone. Nothing required sits in the top 40 percent.

### 4.11 HUD VM fields and inputs

| VM field | Type | Notes |
|---|---|---|
| `driving` | bool | Gates keyboard and sheets |
| `banner` | `Banner { maneuver: ManeuverKind, roundabout_exit: u8?, distance_text, street, shield?, modifier? }` | All strings formatted by the core in the app locale and unit |
| `lanes` | `Vec<Lane { arrows, valid }>` | Empty hides the row |
| `next` | `Option<NextManeuver { maneuver, distance_text }>` | |
| `speed` | `Speed { value_text, unit, over_limit: bool }` | |
| `limit` | `Option<Limit { value_text, style: Vienna or Mutcd, estimated: bool }>` | Sign style from the country table in the core |
| `eta` | `Eta { arrival_text, remaining_text, distance_text, delay_text? }` | |
| `traffic` | `Vec<Segment { from_frac, to_frac, level }>` | `level`: Free, Moderate, Heavy, Stopped |
| `alert_chips` | `Vec<Chip { id, kind, severity, distance_text }>` | Max 2 after core priority |
| `card` | `Option<Card { id, kind, title, subtitle?, actions[2], timeout_s, default_action }>` | AlertCard or FasterRoute |
| `line_state` | `OnLine, OffLine, Lost` plus `rejoin { bearing_rel_deg, distance_text }` | Drawn routes only |
| `mute` | `Voice, AlertsOnly, Muted` | |
| `controls_side` | `Start or End` | |
| `map` | `MapCamera, followed: bool` | `followed=false` shows Recenter |
| `a11y_announcement` | `Option<String>` | The only live text |

Inputs: `TapBanner`, `TapEta`, `TapExit`, `TapReport`, `PickCategory(c)`, `PickSubtype(s)`,
`CancelReport`, `TapMute`, `LongPressMute`, `SetMuteMode(m)`, `TapRecenter`, `MapPanned`,
`CardAction(id, index)`, `CardTimeout(id)` (sent by the core clock, not the UI), `TapReroute`,
`ConfirmEnd`, `DismissSheet`.

Timers are driven by core time (injected clock), not by Compose, so replays are deterministic. The
UI only draws `card.remaining_frac`.

---

## 5. Design tokens

Brand: green #15803D wordmark and "your line", navy #0F1B2D tile, teal accent. Palette taken from
the brand proposal. Every ratio below was computed with the WCAG 2.1 relative luminance
formula in a script during this work (rounded to 2 decimals). WCAG thresholds: 4.5 to 1 normal text,
3 to 1 large text (18pt or 14pt bold, which is 24sp or 18.7sp bold) and UI components or graphics
(SC 1.4.3 and 1.4.11) **[unverified, standard, not re-fetched]**.

### 5.1 Color roles, light

| Role | Hex | Pairs with | Ratio | Use |
|---|---|---|---|---|
| background | #F4F7FA | on-surface #0F1B2D | 16.08 | Screen |
| surface | #FFFFFF | on-surface #0F1B2D | 17.28 | Cards, sheets |
| on-surface-variant | #435468 | on surface #FFFFFF | 7.76 | Secondary text (on background 7.22) |
| primary | #15803D | on-primary #FFFFFF | 5.02 | Filled buttons, selected |
| primary as text on surface | #15803D | surface #FFFFFF | 5.02 | Links in brand color (on background 4.66) |
| primary-container | #DCFCE7 | on-primary-container #14532D | 8.30 | Selected rows, tonal |
| tertiary (link, teal) | #0F766E | surface #FFFFFF | 5.47 | Links, underlined |
| error | #B91C1C | on-error #FFFFFF | 6.47 | Lost route, failures |
| error-container | #FEE2E2 | on-error-container #7F1D1D | 8.20 | Error cards |
| warning | #92400E | surface #FFFFFF | 7.09 | Warning text |
| warning-container | #FEF3C7 | on-warning-container #92400E | 6.37 | Warning cards |
| info | #1D4ED8 | surface #FFFFFF | 6.70 | Info text and icon |
| info-container | #DBEAFE | on-info-container #1E3A8A | 8.49 | Info cards |
| outline (component edge) | #667A90 | background #F4F7FA | 4.11 | Field borders, checkbox edges, needs 3 to 1 |
| outline-variant (decorative) | #D5DEE8 | surface #FFFFFF | 1.36 | Dividers only, never the sole boundary of a control |
| hud-surface | #0F1B2D | on-hud #FFFFFF | 17.28 | TurnBanner, over any map |
| hud-variant text | #A3B4C6 | hud-surface #0F1B2D | 8.15 | Secondary HUD text |
| hud accent | #22C55E | hud-surface #0F1B2D | 7.59 | "Back on route", route progress |

### 5.2 Color roles, dark

| Role | Hex | Pairs with | Ratio | Use |
|---|---|---|---|---|
| background | #0B1522 | on-surface #E8EEF5 | 15.71 | Screen |
| surface | #0F1B2D | on-surface #E8EEF5 | 14.80 | Cards, bars |
| surface-raised | #16324A | on-surface #E8EEF5 | 11.31 | Sheets, chips, banner |
| on-surface-variant | #A3B4C6 | surface-raised #16324A | 6.23 | Secondary text (on background 8.65 per BRAND, on surface 8.15) |
| primary | #22C55E | on-primary #052E16 | 6.54 | Filled buttons |
| primary as text | #22C55E | surface #0F1B2D | 7.59 | Accent text (on background 8.05) |
| primary-container | #14532D | on-primary-container #DCFCE7 | 8.30 | Selected rows |
| tertiary (link, teal) | #5EEAD4 | surface #0F1B2D | 11.68 | Links |
| error | #F87171 | surface #0F1B2D | 6.25 | Error text (on raised 4.78) |
| error-container | #7F1D1D | on-error-container #FEE2E2 | 8.20 | Error cards |
| warning | #FBBF24 | surface #0F1B2D | 10.35 | Warning text (on raised 7.92) |
| info | #60A5FA | surface #0F1B2D | 6.80 | Info (on raised 5.20) |
| outline (component edge) | #5E7388 | background #0B1522 | 3.74 | Edges (on surface 3.53) |
| outline-variant (decorative) | #243B52 | surface #0F1B2D | 1.50 | Dividers only |
| hud-surface | #16324A | on-hud #E8EEF5 | 11.31 | TurnBanner |

### 5.3 Signal banners and speed states (same in both themes)

| State | Background | Text | Ratio | Notes |
|---|---|---|---|---|
| Off the line | #FBBF24 | #0F1B2D | 10.35 | Plus arrow icon and the words "Back to route" |
| Lost route | #B91C1C | #FFFFFF | 6.47 | Plus arrow and the button |
| Over the speed limit | #B91C1C | #FFFFFF | 6.47 | SpeedBadge fills red, shows a "!" glyph at the corner, limit sign gets a 3dp white halo. No flashing |
| GPS weak | #FBBF24 | #0F1B2D | 10.35 | Chip "GPS weak" with a satellite-off glyph |
| Primary button | #15803D light, #22C55E dark | #FFFFFF, #052E16 | 5.02, 6.54 | |
| Disabled | 38 percent of on-surface | n/a | exempt | Disabled controls need no contrast under WCAG, but keep a label |

Over-limit defaults: visual state when speed exceeds the limit by more than the tolerance (5 km/h or
3 mph), one short chime after 3 s over, re-armed after 10 s under the limit. Tolerance is in Settings,
Alerts, Advanced. Defaults are tunable [unverified].

### 5.4 Traffic levels (route line, strip, map)

Color alone fails for color-blind users, so every level has a pattern, a width and a glyph.
Free flow uses the brand route green, so with no traffic the line looks exactly like the brand line.

| Level | Light fill (casing white) | Dark fill (casing #0F1B2D) | Pattern on the line | Width (dp) | Glyph on strip and legend |
|---|---|---|---|---|---|
| Free | #15803D (5.02 on white) | #22C55E (7.59 on navy) | Solid | 10 | none |
| Moderate | #B45309 (5.02 on white) | #FBBF24 (10.35 on navy) | Solid with small white dots every 14dp | 10 | One chevron |
| Heavy | #B91C1C (6.47 on white) | #F87171 (6.25 on navy) | Diagonal white hatch, 45 degrees, 6dp pitch | 12 | Two chevrons |
| Stopped | #7F1D1D (10.02 on white) | #7F1D1D core with #FCA5A5 casing (casing 9.11 on navy, core to casing 5.28) | Cross hatch plus a 3dp end bar | 12 | Bar glyph |

Order is also carried by luminance and width, not only hue. Text labels exist in the trip sheet
("Heavy traffic, 12 min delay") and in TalkBack. Verify with a color-vision simulation before release
(UX-A-12).

### 5.5 Alert severity and shape

Severity is carried by the container shape. The type glyph goes inside it.

| Severity | Shape | Container | Glyph and text | Examples |
|---|---|---|---|---|
| Info | Circle | info-container, #1D4ED8 icon | Navy or white as needed | Faster route, school zone, speed bump |
| Caution | Triangle | warning-container, #92400E icon (dark: #FBBF24) | | Speed camera, police, hazard, road works, heavy traffic ahead, GPS weak |
| Danger | Diamond | error-container, #7F1D1D icon (dark #FEE2E2) | | Over the limit, accident on route, road closed, stopped traffic, lost route |

Each severity also has a different earcon (info 1 short tone, caution 2 tones rising, danger 3 tones
with a lower base), so sound carries it too.

### 5.6 Brand constants on the map

| Item | Day | Night |
|---|---|---|
| Route line | #15803D with 3dp white casing. On a cream map #F2EFE9 the line is 4.37 to 1 (passes 3 to 1) | Gradient #22C55E to #5EEAD4 with 3dp navy casing (7.59 on navy) |
| Puck | Navy disc #0F1B2D 44dp, white arrow, 3dp white ring, 6dp shadow. Navy to route green is about 3.4 to 1, and the white ring separates them | Same. White ring against a dark map is above 15 to 1 |
| Alternative routes | #667A90 at 100 percent, 8dp, solid, with the time in a pill | #8DA2B8 (6.58 on navy) |

### 5.7 Type

Typeface: Inter for Latin, Greek and Cyrillic, bundled as a variable font subset, SIL OFL 1.1
(per BRAND, **[unverified in this pass]**, re-check the Google Fonts license page when bundling).
Chinese falls back to the system CJK face. On AOSP this is Noto Sans CJK (SIL OFL 1.1, **[search]**
the noto-cjk repository is OFL since version 1.002, license file not opened). Decision: do not
bundle Chinese glyphs (the full file is many megabytes). Digits in every locale are Latin tabular
Inter (`tnum`), so the HUD numerals look the same in all languages. Vendor CJK faces on some
Chinese phones differ in weight and metrics, so zh-CN screens get a review on two such devices
(UX-A-17). A later optional "Chinese font pack" can bundle a Noto Sans SC subset.

Arabic and Hebrew (RTL-ready, not launch): Noto Sans Arabic and Noto Sans Hebrew, both expected to
be OFL **[unverified]**.

| Role | sp | Line | Weight | Letter | Use |
|---|---|---|---|---|---|
| hud-distance | 40 | 44 | 700 tnum | 0 | Banner distance |
| hud-street | 22 | 28 | 600 | 0 | Street |
| hud-speed | 32 | 36 | 700 tnum | 0 | Speed badge |
| hud-limit | 28 | 32 | 700 tnum | 0 | Limit sign |
| hud-eta | 24 | 28 | 700 tnum | 0 | Arrival time |
| hud-secondary | 18 | 24 | 500 tnum | 0 | Remaining time and distance, chips |
| label-drive | 20 | 24 | 600 | 0 | Buttons and tiles read while moving |
| display-small | 36 | 44 | 600 | 0 | Onboarding titles |
| headline-medium | 28 | 36 | 600 | 0 | Screen titles when large |
| headline-small | 24 | 32 | 600 | 0 | Sheet titles |
| title-large | 22 | 28 | 600 | 0 | Top app bar |
| title-medium | 16 | 24 | 600 | 0.15 | Row titles |
| title-small | 14 | 20 | 600 | 0.1 | Section headers |
| body-large | 16 | 24 | 400 | 0.5 | Body |
| body-medium | 14 | 20 | 400 | 0.25 | Secondary body (Parked only) |
| body-small | 12 | 16 | 400 | 0.4 | Captions (Parked only) |
| label-large | 14 | 20 | 600 | 0.1 | Parked buttons |
| label-medium | 12 | 16 | 600 | 0.5 | Chips (Parked) |

Rules: minimum 12sp anywhere (label-small is raised to 12). Text read while moving is 16sp or more.
All text in `sp`. Line height for zh-CN is 1.1 times the table value. Tabular figures on every number
that changes (distance, speed, time). Sentence case everywhere.

### 5.8 Spacing, shape, elevation

| Token | Value (dp) | Token | Value (dp) |
|---|---|---|---|
| space-1 | 4 | space-5 | 24 |
| space-2 | 8 | space-6 | 32 |
| space-3 | 12 | space-7 | 48 |
| space-4 | 16 | space-8 | 64 |
| target-min | 48 | target-drive | 56 |
| target-primary | 64 | screen margin | 16 (HUD 8) |

| Shape | Radius (dp) | Use |
|---|---|---|
| shape-sm | 8 | Chips in lists, tags |
| shape-md | 12 | Text fields, rows |
| shape-lg | 16 | Buttons (all sizes), tiles |
| shape-xl | 20 | HUD cards, ETA bar top |
| shape-sheet | 28 | Bottom sheets (Material 3 default) |
| shape-full | 50 percent | Chips, puck, speed badge, FAB-like round buttons |

| Elevation | Use |
|---|---|
| Level 0 | Screen, list rows |
| Level 1 (1dp, tonal) | Cards in settings |
| Level 3 (6dp shadow plus tonal surface plus 1dp hairline in `outline-variant`) | Everything floating over the map: banner, cards, controls |
| Scrim | Sheets over Home use the Material scrim at 32 percent. Sheets on the HUD use no scrim, the map must stay readable |

Tonal elevation, no arbitrary shadows. Hairlines are decorative (the shadow is what separates).

### 5.9 Motion

Base: Material 3 easing. Standard is cubic-bezier(0.2, 0, 0, 1). Emphasized decelerate is (0.05, 0.7,
0.1, 1). Emphasized accelerate is (0.3, 0, 0.8, 0.15). These values were read from the Material
Components Android motion doc **[search]**. The duration token names and exact milliseconds were not
confirmed on the official page, so Drawnway defines its own and does not claim they are M3 values.

| Token | ms | Easing | Use |
|---|---|---|---|
| motion-instant | 0 | n/a | Reduced motion, state flips |
| motion-fast | 100 | standard | Press feedback, chip state |
| motion-base | 200 | standard | Card and sheet enter, toggles |
| motion-slow | 300 | emphasized decelerate in, emphasized accelerate out | Day and night cross-fade, sheet expand. This is the ceiling on the Drive HUD |
| motion-countdown | linear | linear | Countdown rings and bars (they are progress, not decoration) |
| motion-camera | 400 | standard | Map camera moves outside the HUD (Preview). On the HUD the camera moves are continuous follow, not animated transitions |

Rules: exits are faster than enters (about 70 percent). Animate only transform and opacity. Nothing on the HUD
animates longer than 300 ms except countdowns (BRAND rule). No looping animation on the HUD, no pulse,
no flashing. The one exception is the countdown ring.

Reduced motion rule: if the system animator duration scale is 0 or the user enables "Remove animations",
all tokens become `motion-instant` or a 100 ms cross-fade. The camera jumps instead of flying. Countdown
rings become stepped, redrawn once a second, and the seconds are always printed as a number. Splash
falls back to the static final frame (BRAND). Add an in-app "Reduce motion" switch under Map, Advanced
that forces this behavior regardless of the system setting.

Haptics: tick (confirm, alert appears), double tick (danger), none for countdowns.

---

## 6. Component inventory

Naming: Compose composables in the `design` module, one file each, stateless, driven by VM data.
State column is the full list; each one needs a preview and a screenshot test (light, dark, 1.0 and 2.0 font scale, LTR and RTL).

| # | Component | Purpose | Key spec | States |
|---|---|---|---|---|
| 1 | TurnBanner | Next maneuver | Section 4.2. Icon 72, distance 40sp, street 22sp, hud-surface | Normal, Close (under 100 m: distance numeral gets the accent color #22C55E on navy, text unchanged), Roundabout (icon with exit number 1 to 8), Arrive, Recalculating (spinner replaces icon, text "Recalculating"), Unknown street, Hidden by OffRoute |
| 2 | LaneRow | Lane guidance | 40 by 48 lane icons, valid full, invalid 40 percent | Hidden, Shown, Highlight (current lane known: valid lane has a 3dp underline) |
| 3 | SpeedBadge | Current speed | 72 circle, 32sp number, 12sp unit | Normal, Over limit (red fill, "!"), No speed (GPS weak: a satellite-off glyph replaces the number), Scaled (font scale) |
| 4 | SpeedLimitSign | Posted limit | Vienna: 64 circle, white fill, 6dp ring #C8102E, number black. MUTCD: 64 by 80 rounded rectangle, white, 3dp black border, "SPEED LIMIT" 12sp caps, number 28sp. Signs are fixed colors, not themed, because recognition beats the theme | Known, Estimated (dashed ring or border plus "~"), Conditional (small clock glyph, school or time window), Hidden |
| 5 | EtaBar | Arrival, time, distance, exit | 72 tall, Exit 56 | Normal, Delay (delay text in warning color plus "+4 min" with a clock glyph), Offline ("Offline" tag), Two-row (font scale 1.6+), Arriving (under 200 m, shows "Arriving") |
| 6 | TrafficStrip | Route traffic overview | 12 tall, patterns per 5.4, glyph markers 16 | Data, No data (neutral line), Loading (static, no shimmer), Stale (hatched label "older than 10 min" in the trip sheet) |
| 7 | AlertChip | Passive alert annunciator | 56 tall, shape per severity, glyph 32, distance 20sp | Approaching (distance counts down), At (distance "now"), Passed (fades out 200 ms), Muted type (not shown) |
| 8 | AlertCard | Interactive alert | 140 to 176 tall, title 24sp, subtitle 18sp, 2 buttons 64 tall, timeout bar 4dp | Question (still there?), Notice (one button "OK"), Danger, Timeout (closing), Reduced motion (stepped ring) |
| 9 | ReportButton | Open the report sheet | 64 circle, filled primary, glyph 32 "flag with plus" | Ready, Disabled (no GPS, with TalkBack reason), Hidden (switch off) |
| 10 | ReportGrid | Pick a category | 2 by 3 tiles, 96 tall, glyph 40 plus label 20sp | Open, Selected (tile fills with primary-container), Countdown (collapsed bar), Sent, Queued (no network), Error |
| 11 | CountdownButton | Button that acts on timeout | 64 tall, ring 4dp around the label, seconds printed | Idle, Running, Paused (user touches the card for longer than 400 ms: timer pauses for 5 s, once), Done, Reduced motion |
| 12 | RouteCard | Saved drawn route | 88 tall, 160 wide in rows, 56 thumbnail, name 16sp, "12.4 km, 38 min" 14sp | Default, Pressed, Pinned (pin glyph), Selected (list mode), Missing file, Importing |
| 13 | PlaceRow | Search result, recent, favorite | 64 tall. Glyph 24 in a 40 circle, title 16sp, subtitle 14sp, distance end, 48dp min leading target | Default, Recent (clock glyph), Home or Work, Favorite, Loading (static skeleton) |
| 14 | SearchField | Search input | 56 tall, shape-md, mic 48 inside, clear 48 inside | Idle, Focused, Typing, Voice listening (static mic fill with "Listening", no pulse), Locked (Driving: tap shows the park or voice message), Passenger override on, Error (no network) |
| 15 | FeatureSwitchRow | One setting with a switch | 64 tall, title 16sp, summary 14sp (only if needed), switch 48 target at the end | On, Off, Disabled by master switch (dimmed plus "Off by Driving assistance" caption), Loading |
| 16 | VoicePackRow | Voice pack item | 72 tall. Name, language, size, author, play-sample 48 | Available, Downloading (progress), Installed, Selected (radio filled), Update, Invalid file, Playing sample |
| 17 | PermissionCard | Explains and requests a permission | Icon 40, title 22sp, 2 lines of why, primary button 56 | Not asked, Granted (check glyph plus text), Denied once, Denied permanently (button becomes "Open settings"), Optional (skippable) |
| 18 | ConsentCheckbox | Clickwrap | 48 box inside a 56 row, label 16sp with underlined links | Unchecked (Agree disabled), Checked, Error (not accepted, text "Tick to continue") |
| 19 | OffRouteBanner | Way back to the line | Same footprint as TurnBanner. Arrow 72, text 22sp, distance 40sp, optional button 56 | OffLine (amber), Lost (red, button), Rejoining (green accent, 1.5 s), GPS weak (no arrow, text "Waiting for GPS") |
| 20 | MapPuck | User position | 44 disc, white ring 3, arrow | Tracking, No heading (dot), GPS weak (hollow ring, gray), Dead reckoning (dashed ring), Stationary (arrow dims 20 percent after 3 s), Parked map (north-up, no arrow) |
| 21 | ManeuverIcon | Turn, lane, chip glyphs | Vector, 24 to 72, fixed shapes, never mirrored | One per kind (section 8.3). Roundabout is drawn from `exit_angle` |
| 22 | TripSheet | ETA bar tap content | Bottom sheet, 56 rows | Route, Overview, Share ETA (off by default sharing), Sound, End |

Shared rules for all: 56dp or larger when Driving, visible focus ring (3dp, primary), pressed state
at 12 percent overlay, content description from a string resource, previews in 4 locales including a
pseudo-RTL one.

---

## 7. Settings tree

### 7.1 Principles

| Rule | Decision |
|---|---|
| Size | 8 top-level items. Each screen has at most 8 rows. Rare options go under "Advanced" on the same screen (collapsed, not a new level) |
| Defaults | Every feature is ON by default. Every setting is stored in the core (the `settings` module) |
| One global switch | At the top of Settings: **Driving assistance** (on). Turning it off disables all optional intelligence at once: alerts, speed warnings, traffic, faster routes, community reports, sounds for alerts. Plain turn-by-turn and the drawn route remain. Per-feature switches keep their values and show as disabled ("Off by Driving assistance") |
| Not covered by the global switch | Privacy items (they are opt-in and independent), Language and units, Map theme, Voice guidance itself |
| Opt-in exceptions | Sharing anonymous traffic data and crash reports are OFF by default. They send data out. This is an explicit exception to "everything on" |
| Parked only | Settings open only when `driving` is false. While Driving the gear is hidden |
| Search | A search field on the root screen is added after 40 settings. Not in v1 |

### 7.2 Tree

| # | Item | Rows (default) | Advanced |
|---|---|---|---|
| 0 | Driving assistance (master) | Switch (on) | n/a |
| 1 | Sound and voice | Voice guidance (on). Voice pack (row, opens V). Volume (slider, follows media volume by default). Voice style: Less chatty, Normal, Detailed (Normal). Spoken alerts (on). Alert sounds (on). Test voice (button) | Audio output: media or call channel (media). When something else is playing: lower it or pause it (lower). Speak street names (on). Speak limit changes (off). Speak speed over limit (on) |
| 2 | Alerts | Speed cameras (on, with note "Rules differ by country. Check local law."). Speeding warning (on). Police (on). Accidents (on). Hazards (on). Road works and closures (on). Traffic ahead (on). Show other drivers' reports (on). "Still there?" questions (on) | Speed tolerance (5 km/h or 3 mph). Speed bumps (on). Railway crossings (on). School zones (on). Alert distance: Auto, Earlier, Later (Auto). Minimum severity for chips: Info, Caution, Danger (Info). Cooldown per alert (Auto) |
| 3 | Navigation | Faster-route prompts (on). Reroute (free routes): Never, Ask, Automatic (Ask). Drawn routes, off the line: Banner only, Ask to re-route, Automatic (Ask). Avoid tolls (off). Avoid highways (off). Keep screen on while navigating (on). Show speed and limit (on) | Avoid ferries (off). Avoid unpaved roads (on, which means avoided). Controls side: End or Start (End). Start behavior for drawn routes: Ask, Join nearest, Go to start (Ask by distance). Off-line sensitivity: Normal, Strict, Relaxed (Normal). Background navigation notification (on). Passenger mode allows typing while moving (off, reset each drive) |
| 4 | Map | Theme: Auto, Light, Dark (Auto). Show traffic on map (on). Show alert icons on map (on). Follow heading (on, north up off). Auto zoom with speed (on) | Reduce motion (follows system). Map labels size: Normal, Large (Normal). 3D buildings (off, if supported). Always-visible attribution (fixed on, not a switch) |
| 5 | Languages and units | App language (picker, "System default" first, then English, Portugues (Brasil), Espanol, Chinese Simplified shown in its own script). Units: Auto, Metric, US, UK (Auto). Time format: System | Voice language (follows app). Local digits (off, HUD numerals stay Latin). Speed limit sign style: Auto by country, Vienna, MUTCD (Auto) |
| 6 | Privacy | Share anonymous traffic data (**off**). Search history on this device (on). Clear search history (button). Clear recent places (button). Terms of use, Privacy policy (links). Account: "No account needed" (info row) | Crash reports (**off**). Export my data (zip). Delete all local data (button, confirm). Rotating ID reset (button, visible only when sharing is on). Show what was sent (log, visible only when sharing is on) |
| 7 | Routes and offline data | Route library (row). Import GPX or KML (row). Storage used (info). Clear map cache (button) | Cache size limit (500 MB). Traffic cache lifetime (Auto). Export all routes as zip. Offline maps (row appears only when the feature ships, no "coming soon" stubs) |
| 8 | About and legal | Version and what's new. Terms of use. Privacy policy. Community guidelines. Licenses (generated list). Source code. Report a problem. Credits | n/a |

Settings VM: `settings.sections[]`, each `Row { id, kind: Switch|Choice|Slider|Action|Info|Link, title, summary?, value, enabled, disabled_reason?, advanced: bool }`.
Inputs: `SetSwitch(id, bool)`, `SetChoice(id, value)`, `SetSlider(id, f)`, `Tap(id)`.
Defaults and migrations live in the core's `settings` module. Compose draws rows from `Row`, so adding a setting needs no Kotlin change.

Advanced behavior: a single row "Advanced" at the bottom of the screen expands in place (not a new
screen) so the count of screens stays at 9. State is remembered per screen.

---

## 8. Accessibility and internationalization rules

### 8.1 Accessibility

| Area | Rule |
|---|---|
| Touch targets | 48dp Parked, 56dp Driving, 64dp primary Driving. 8dp minimum gap, 12dp Driving. Verified against the Google 48dp guidance **[verified]** |
| Contrast | 4.5 to 1 text, 3 to 1 large text and UI, computed in section 5. Map graphics 3 to 1 against both the map and the casing |
| TalkBack | Every interactive element has a role and a label from a string resource. Icon buttons carry a name that says the action ("Report an incident"), never the glyph ("flag") |
| Live announcements | The HUD does not use live regions for distance ticks. Voice guidance is the audio channel, and a screen reader on top would collide with it. Only `a11y_announcement` is announced, politely, when a maneuver step changes, and assertively once for danger cards |
| Reading order | Banner, lane row, chips, alert card, speed, ETA, controls |
| Custom actions | AlertCard exposes its two buttons as accessibility actions so TalkBack users can answer without finding the buttons |
| Switch access | Every control is reachable, no gesture-only interaction. Map pan has buttons for the four directions in Parked mode |
| Font scale | Up to 200 percent everywhere (section 4.7 for the HUD exception), with no clipped text. Check at 1.0, 1.3, 1.6, 2.0 |
| Display size | Layouts use dp and weights, no fixed pixel positions |
| Motion | Section 5.9. No flashing above 3 flashes per second (there is none) |
| Color | Never alone (principle P9, patterns in 5.4 and shapes in 5.5) |
| Captions and sound | Alert earcons are always paired with a visual twin for deaf and hard of hearing drivers. Haptics are optional but on by default |
| Timeouts | Countdown cards pause once for 5 s if touched and held, so slow users are not cut off. The safe default still applies |
| Cognitive | One idea per card. No jargon ("reroute" is shown as "Find another way" in plain strings, keys keep the technical name) |

TalkBack label patterns (strings, with plurals and positional arguments, I18N-04):

| Element | Label template |
|---|---|
| TurnBanner | "Next: {maneuver} in {distance} onto {street}" |
| SpeedBadge | "Speed {value} {unit}" plus ", over the limit" when over |
| SpeedLimitSign | "Speed limit {value} {unit}" plus ", estimated" |
| AlertChip | "{type} ahead in {distance}, {severity}" |
| Report button | "Report an incident" |
| Mute | "Voice guidance on, double tap to mute" or "Voice guidance muted, double tap to unmute" |
| TrafficStrip | "Traffic on your route: {summary}", for example "free, then heavy for 3 kilometers" |
| CountdownButton | "{label}, {seconds} seconds left" updated only at 5, 3, 1 |

### 8.2 Internationalization

Launch languages: English (source), Portuguese (Brazil), Spanish (neutral Latin American), Chinese (Simplified).
RTL-ready: layouts use `start` and `end`, never `left` and `right`. Pseudo-locales `en-XA` and `ar-XB`
are enabled in debug builds (I18N-05).

| Area | Rule |
|---|---|
| Strings | All text in Android string resources, plurals and positional placeholders, no concatenation. The Rust core formats navigation text from Fluent bundles and sends finished strings in VMs, so Android resources cover only chrome and labels |
| Per-app language | `LocaleManager` and the AppCompat backport with `autoStoreLocales`, with a generated `LocaleConfig` **[verified]** (Android 13 feature, `generateLocaleConfig` from AGP 8.1). The activity hosting Compose extends `AppCompatActivity` for the picker to work on API 32 and below **[verified]** |
| Text expansion budget | Design every fixed-width element for +30 percent for Portuguese and German over English, +25 percent for Spanish, and for Chinese about 40 percent fewer characters but taller lines. Test with `en-XA` (long) |
| Budgets | Button label 18 characters English, allowed to wrap to 2 lines when Parked, never wraps while Driving (shorten the string instead). Alert title 24 characters, 2 lines max. Street name 2 lines. Settings row title 2 lines, summary 3 lines |
| Chinese | Line height 1.1 times the Latin value. No letter spacing. Text does not use italics. Line breaking uses the platform CJK rules. No truncation in the middle of a word group. Test on a small device (I18N-09) |
| No text in images | Icons, signs and lane images contain no letters. The only exception is the MUTCD "SPEED LIMIT" which is drawn as text from a string resource, so it translates |
| Numbers and units | Formatted in the core (`dw-voice`) from locale and unit setting: separators, digit shapes, 12 or 24 hour time, and units. Never in Kotlin string concatenation. HUD digits are Latin by default |
| Distance rounding | Metric: under 1 km rounds to 50 m ("300 m"), 1 to 10 km one decimal, above 10 km whole. US: feet to the nearest 100 under 0.2 mi, then tenths of a mile. UK: yards and miles. Speed in mph in the UK and US |
| Right to left | Mirrored: back arrows, list chevrons, text and row layout, progress and TrafficStrip direction, ETA bar order (exit stays at the start side), sliders, navigation. Not mirrored: maneuver icons (left means left), lane arrows, speed limit signs, clocks, checkmarks, the compass and recenter glyphs, map controls position (physical side setting), the map. Roundabout direction follows the country (counterclockwise in right-hand traffic) and never the UI direction. This matches Material's bidirectionality guidance (directional icons mirror, time and universal icons do not) **[search]** and the Compose `Icons.AutoMirrored` set **[search]** |
| Voice | Prompts follow the app language. If no TTS voice exists for it, fall back to English and show a card "No voice for this language. Install one" with a link to the system TTS settings (I18N-06) |
| Maps | Place names show in the local language plus the app language when both exist, in that order, so a driver can match signs |
| Dates | Locale format, no relative words that do not translate |

### 8.3 Maneuver icon set (not mirrored)

Kinds: depart, straight, slight left and right, left and right, sharp left and right, u-turn left and
right, merge left and right, keep left and right (fork), ramp left and right, roundabout (exit
n of 8, plus exit angle), roundabout u-turn, ferry, arrive (left, right, straight), unknown. 24 icons plus
roundabout drawn parametrically. Source: original artwork (BRAND rule, no OsmAnd artwork).

---

## 9. Android Auto

The Car App Library has no Compose. Only templates are allowed, so Android Auto is a second renderer of
the same core VMs, mapped into templates. A separate module (`platform-auto`) holds this.

### 9.1 Screen mapping

| Drawnway screen | Template | Notes |
|---|---|---|
| Home | `MapWithContentTemplate` with a List or Grid content template | Home, Work, recents and recent drawn routes. Item count comes from the host (`ConstraintManager`) **[verified]**, never hardcoded. Place rows have 2 actions max |
| Search | `SearchTemplate` | While Driving the keyboard is not offered by the host in my understanding **[unverified]**. Show recents and voice. Search results are a list |
| Route library | `ListTemplate` | Most recent drawn routes only. Full library on the phone |
| Route preview | `MapWithContentTemplate` with a List (one row per route option, Start as a row action) or a Pane | Highlight the route on the map and show a marker per place (guideline SHOULD) **[verified]** |
| Drive HUD | `NavigationTemplate`: routing card (current step, lanes, next step), travel estimate card, action strip (up to 4 actions) and map action strip (up to 4) | Action strip: Mute, Report, End. Map action strip: Recenter, Zoom (and Pan if the app supports panning, which then must show a pan button) **[verified]** |
| Report | `GridTemplate` with the 6 tiles, then back to `NavigationTemplate` | Flow Navigation, Grid, Navigation uses 2 templates, within the 5 step limit. The last template of a task must be Navigation, Pane, Message, MediaPlayback, SignIn or LongMessage, not a Grid or List **[verified]**, so the flow always ends on Navigation, which also resets the quota |
| Still there? card, Faster route prompt, Speed camera warning | `Alert` inside the NavigationTemplate | Title, optional subtitle and icon, a progress bar for the timeout, up to 2 buttons, one may be a timed button **[verified]**. Duration 10 s **[verified, recommended]**. An alert does not survive leaving the NavigationTemplate. To update an alert make a new `alertId` **[verified]** |
| Off-line banner | Routing card message state (up to 2 lines plus an icon) **[verified]**, plus an Alert for "Lost route" | Never use alerts for primary navigation info such as turns or arrival **[verified]** |
| Arrival | Routing card message state, then NavigationTemplate ends | `NavigationManager.navigationEnded()` only when the user really finished, a reroute uses `setLoading(true)` **[verified]** |
| Onboarding (O1 to O3) | `MessageTemplate`: "Open Drawnway on your phone to finish setup" | No clickwrap on the car screen |
| Settings, Voice packs, About | none | Phone only. Parked task on the phone |

### 9.2 Required behavior

| Requirement | Source |
|---|---|
| Declare category `androidx.car.app.category.NAVIGATION` and permission `androidx.car.app.NAVIGATION_TEMPLATES`, plus the map drawing permission | **[verified]** |
| Handle navigation intents (`geo:`, voice assistant) | **[verified]** (NF-6) |
| Call `NavigationManager.navigationStarted`, `updateTrip` at intervals, `navigationEnded`, and handle `onStopNavigation` | **[verified]** |
| Provide turn-by-turn notifications (ongoing, category navigation, `CarAppExtender`) when the driver is outside the Navigation template. TBT HUNs are suppressed while the app shows routing information on the car screen | **[verified]** |
| Request audio focus with `USAGE_ASSISTANCE_NAVIGATION_GUIDANCE` and `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` | **[verified]** |
| Implement `onAutoDriveEnabled` to simulate the drive for Play review (the core's `dw-sim` is reused) | **[verified]** |
| Draw only map and driving content on the template surface | **[verified]** (NF-2) |
| Draw a light or dark map when the host asks | **[verified]** (MR-1) |
| Text on the map 24dp or larger, icons and markers 36 by 36dp or larger (SHOULD) | **[verified]** |
| Cluster display: only map tiles, dark theme strongly recommended, no input | **[verified]** (NF-9) |
| Refresh duration and distance during the drive. Indicate when a task will change the route | **[verified]** (SHOULD) |
| Test on the Desktop Head Unit and the Automotive emulator | **[verified]** |

### 9.3 Not allowed or avoided on Android Auto

| Not allowed | Why |
|---|---|
| Compose or any custom view hierarchy | Templates only |
| More than 5 templates in a task, or ending on a list or grid | Host enforces it and shows an error then closes the app **[verified]** |
| Text entry while Driving (keyboard) | Parked-only in the guidelines and my reading of the host **[unverified exact rule]** |
| Long text, Sign-in, Long message while Driving | Parked-only templates **[verified]** |
| Ads in notifications, or promotional content | Quality rule DD-1 **[search]** |
| Content other than map and driving content over the map surface | NF-2 **[verified]** |
| Settings, voice pack browser, the clickwrap, import | Not driving tasks. Phone only |
| Custom alert layouts, more than 2 alert buttons, alerts for turn or arrival info | Alert API **[verified]** |
| Two navigation apps sharing the cluster or notifications | The host arbitrates through `NavigationManager` **[verified]** |

Glyph set on the car screen uses the same icons from the same source as the phone, supplied as `CarIcon` vectors.

---

## 10. Screen specifications (view model plus inputs)

Each screen has one VM and a closed list of inputs. Strings in VMs are already formatted by the core.

### 10.1 O1 Language

| VM field | Notes |
|---|---|
| `languages[]` | `{ tag, native_name, selected }` for en, pt-BR, es, zh-Hans, then "Other (system list)" |
| `detected` | The device language, preselected if supported, else English |
| `continue_enabled` | true |

Inputs: `Select(tag)`, `Continue`, `OpenSystemLanguageList`. Layout: one list, 56dp rows, one
filled button 64dp. Changing language re-renders the screen live. 1 tap to confirm when the detected
language is right.

### 10.2 O2 Safety and terms (clickwrap)

| VM field | Notes |
|---|---|
| `title` | "Before you drive" |
| `points[]` | 5 short points (LEGAL-01 draft): judgment and accuracy, follow signs and the law, do not use the phone while driving, camera and police alerts and local law, reports are unverified |
| `terms_link`, `privacy_link` | Open in an in-app page, readable offline |
| `accepted` | bool (checkbox) |
| `version` | Terms version, stored with timestamp (LEGAL-04) |

Inputs: `ToggleAccept`, `Agree` (enabled only when accepted), `OpenTerms`, `OpenPrivacy`. Rules:
the checkbox starts unticked, the button is disabled until it is ticked, no pre-ticked box, the screen
is shown again when `version` changes. The screen has no secondary "Skip". Parked only.

### 10.3 O3 Permissions

| VM field | Notes |
|---|---|
| `cards[]` | `PermissionCard` items: Location (required, shows the prominent disclosure text before the system prompt, LEGAL-05), Notifications (needed for the navigation notification on API 33 and up, optional), Share anonymous traffic data (optional, **off**, own disclosure text, own switch) |
| `can_continue` | true after location is granted or the user chooses "Not now" (the app works with a place search, but cannot navigate by GPS) |

Inputs: `Request(card)`, `OpenAppSettings`, `Skip(card)`, `Continue`. 3 screens total for first run
(UX-11). Decision to review with the lawyer (LEGAL-10): the traffic opt-in is a card inside this screen,
not a fourth screen. If review requires a separate screen it becomes a fourth.

### 10.4 H Home

| VM field | Notes |
|---|---|
| `map` | Camera, puck state, traffic overlay on or off |
| `search_hint` | "Where to?" |
| `chips[]` | Home, Work (set or "Set Home"), up to 4 recents |
| `routes[]` | `RouteCardVm { id, name, length_text, duration_text, thumbnail, pinned }` newest first |
| `sheet` | Peek or expanded |
| `banner` | Optional: "Resume your drive" if a session exists, "GPS weak", "Offline" |
| `driving` | bool, hides routes and settings |

Inputs: `TapSearch`, `TapChip(id)`, `TapRoute(id)`, `TapSettings`, `TapImport`, `TapResume`,
`SheetChanged(state)`, `MapMoved`. Layout: the sheet peek is 168dp: search field 56, chips row 56, routes
row 96 with margins. Settings gear is a 48dp icon at the top end.

### 10.5 S Search

| VM field | Notes |
|---|---|
| `query` | text |
| `keyboard_enabled` | false while Driving unless passenger override |
| `locked_message` | "Park to type, or use your voice" |
| `results[]` | `PlaceRowVm { id, title, subtitle, distance_text, kind }` max 8, includes matching saved routes |
| `recents[]` | Shown when the query is empty |
| `categories[]` | Fuel, Food, Parking, Charging chips |
| `state` | Idle, Searching, NoResults, Offline, Error |

Inputs: `Type(text)`, `Voice`, `Tap(id)`, `Clear`, `Back`, `ToggleCategory(c)`, `PassengerOverride`
(confirmation sheet, resets each drive).

### 10.6 R Route library

| VM field | Notes |
|---|---|
| `routes[]` | RouteCard list sorted by recent, pinned first, with search by name |
| `selection_mode` | for delete and export |
| `empty_state` | Illustration-free text, "No routes yet. Import a GPX or KML file." with an Import button |

Inputs: `Tap(id)` (opens Preview), `LongPress(id)` (selection), `Pin(id)`, `Rename`, `Delete(ids)`
with Undo snackbar 6 s, `Export(ids)`, `Import`. Parked only.

### 10.7 P Route preview

| VM field | Notes |
|---|---|
| `kind` | Place or DrawnLine |
| `options[]` | Up to 3: `{ id, duration_text, distance_text, via, delay_text?, tags[] }`, first is selected |
| `line` | For DrawnLine: length, join_mode (JoinNearest or GoToStart), distance to line |
| `start_label` | "Start", or "Go to start", or "Join the line" |
| `traffic` | Strip data for the selected option |
| `warnings[]` | "Toll road", "Ferry", "Closed ahead" (each with icon and text) |

Inputs: `SelectOption(id)`, `SetJoinMode(m)`, `Start`, `Back`. Map pins show start, end and the selected
route in route green, alternatives in gray with time pills.

### 10.8 RS Report sheet, AC Alert card, FR Faster-route prompt

Specified in 3.5, 3.6, 4.9 and 4.11. Inputs `PickCategory`, `PickSubtype`, `CancelReport`, `CardAction`.

### 10.9 A Arrival

| VM field | Notes |
|---|---|
| `kind` | Place or LineFinished |
| `title` | "You have arrived" or "Route finished" |
| `summary` | Distance, duration, average speed |
| `actions` | Done (primary, 64). For lines also "Ride it again" (tonal) |
| `auto_close_s` | 30 |

Voice says "You have arrived". Nothing is uploaded at arrival, and nothing asks for a rating.

### 10.10 V Voice packs

| VM field | Notes |
|---|---|
| `packs[]` | `VoicePackRowVm { id, name, lang, author, license, size_text, state, selected }` |
| `filter_lang` | defaults to the app language |
| `tts_note` | Shown when the system TTS has no voice for the language |

Inputs: `Select(id)`, `Download(id)`, `Remove(id)`, `PlaySample(id)`, `ImportFile`, `Retry(id)`.
Manifest and validation come from `dw-voice` (no code inside packs). Parked only. "Record your own
voice" arrives with VOICE-04.

### 10.11 L About and legal

| VM field | Notes |
|---|---|
| `hero` | App tile 72dp, wordmark, version, tagline |
| `credits[]` | OpenStreetMap contributors (ODbL 1.0, link to the OSM copyright page), the routing and rendering engines, the traffic data provider (attribution text from its contract), voice pack authors |
| `licenses[]` | Build-generated list |
| `links[]` | Terms, Privacy, Community guidelines, Source code |
| `warranty` | "No warranty. Always follow traffic rules and signs." |

Rules carried from BRAND: credits visible without scrolling past the first screen on a 360 by 640 dp
device and never collapsed, rows 48dp, link text underlined in the link color. The OSM attribution also
appears on the map itself (small, tappable) on every screen that shows a map. Note: the old BRAND About
text credited OsmAnd for the engine. Drawnway 2 carries no OsmAnd code, so that credit is removed here
unless the architecture later reuses it, to be confirmed in ADR 0001.

---

## 11. UX acceptance checklist (for backlog stories)

Each item has an id for use in a story's "Done when". Measure on the reference device class
(mid-range Android 13 or later phone, 360 by 800 dp, 60 Hz) and the emulator for layout.

### A. Visual and interaction

| Id | Check | Pass |
|---|---|---|
| UX-A-01 | Touch target sizes | Every control 48dp or more Parked, 56dp or more Driving, primary 64dp. Automated test over the semantics tree |
| UX-A-02 | Contrast | Every text and icon pair in section 5 meets its ratio, checked by a token test from the hex values, light and dark |
| UX-A-03 | Min text size | No text under 12sp, nothing read in motion under 16sp |
| UX-A-04 | Font scale | HUD, Home, Search, Preview and Settings pass screenshot review at 1.0, 1.3, 1.6, 2.0 in portrait and landscape, no clipped text |
| UX-A-05 | Dark and light | Every screen has both schemes, screenshot-tested |
| UX-A-06 | Edge-to-edge | Content draws behind system bars, no target inside the 24dp gesture zone, predictive back works on API 35 and 36 |
| UX-A-07 | One primary action | Each screen and card has one filled button |
| UX-A-08 | HUD animation | No animation longer than 300 ms except countdowns, no looping animation, verified by a recorded trace |
| UX-A-09 | Reduced motion | With animations disabled every screen is usable, camera jumps, countdown shows numbers |
| UX-A-10 | Keyboard lock | At 8 km/h or more search has no keyboard. Override works and resets each drive |
| UX-A-11 | Auto-dismiss | Every transient has a visible countdown and a safe default, timers in 4.9 match the values |
| UX-A-12 | Color independence | All traffic levels and severities are distinguishable in grayscale and in a deuteranopia, protanopia and tritanopia simulation |
| UX-A-13 | RTL | Pseudo-RTL (`ar-XB`) review of all screens: mirrored and non-mirrored lists in 8.2 respected |
| UX-A-14 | Text expansion | `en-XA` build shows no truncated button or title |
| UX-A-15 | TalkBack | All screens traversable with TalkBack, every control has a label, AlertCard actions available as custom actions |
| UX-A-16 | Back behavior | System Back never ends a drive without the confirm sheet |
| UX-A-17 | Chinese | zh-CN reviewed on a stock Android and on two vendor-font phones |
| UX-A-18 | No text in images | Search for text in raster or vector assets returns none (except string-driven signs) |

### B. Flows and timing

| Id | Check | Pass |
|---|---|---|
| UX-B-01 | Start to a searched place | 3 taps at most, from Home to HUD |
| UX-B-02 | Start Home, Work or a recent | 2 taps |
| UX-B-03 | Start a saved drawn route | 2 taps from Home |
| UX-B-04 | Import via share sheet | 2 taps in Drawnway, nothing uploaded |
| UX-B-05 | Report | 2 taps to send, 5 s auto-send, Cancel works up to the last second |
| UX-B-06 | Still there? | 1 tap, 10 s auto-dismiss without a vote |
| UX-B-07 | Faster route | 1 tap or timeout per policy, declined route not offered again for 5 min |
| UX-B-08 | Mute | 1 tap, state visible, 2 s confirmation |
| UX-B-09 | End route | 2 taps, 8 s auto-close keeps the route |
| UX-B-10 | First run | 3 screens or fewer, under 60 s with a detected language and no typing |
| UX-B-11 | Task flow on Android Auto | Every flow within 5 template steps and ends on Navigation, Pane or Message |

### C. Performance and quality

| Id | Check | Pass |
|---|---|---|
| UX-C-01 | Time to first map | Cold start to first rendered map frame within 2.0 s (target, p75 on the reference device, to be measured in M0) |
| UX-C-02 | Time to puck | Puck on the map within 5 s of start with a recent location, within 15 s from cold GPS (targets) |
| UX-C-03 | Start to HUD | After tapping Start, HUD with the first instruction within 1.5 s for a cached route (target) |
| UX-C-04 | Frame time | HUD stays under 16 ms per frame at p95 over a 30 min replay (target) |
| UX-C-05 | Alert budget | Over the five test routes: at most 2 voice alerts per km in Normal voice style, none repeated inside its cooldown |
| UX-C-06 | Alert latency | From core event to pixels within 100 ms and to the speaker within 300 ms (targets) |
| UX-C-07 | Glance test | 90 percent of tested HUD states understood within 2 s by 5 testers |
| UX-C-08 | Crash-free on replay | 30 min replay with alerts, reports and font changes, no crash or ANR |

### D. Privacy and legal in the UI

| Id | Check | Pass |
|---|---|---|
| UX-D-01 | Clickwrap | Checkbox unticked by default, button disabled until ticked, acceptance version and timestamp stored |
| UX-D-02 | Location disclosure | Prominent disclosure shown before the system permission prompt |
| UX-D-03 | Sharing opt-in | Traffic data sharing is off by default and one tap to withdraw, with its own disclosure |
| UX-D-04 | No account | No sign-in screen anywhere in v1 |
| UX-D-05 | Attribution | OSM credit on the map view and in About, no collapse |
| UX-D-06 | Camera note | Local-law note next to the speed camera switch |

---

## 12. Open decisions and unverified items

| # | Item | Status |
|---|---|---|
| 1 | NHTSA 2 s per glance and 12 s total: from search snippets of the DOT release and the 2013 Federal Register notice, text not opened. Non-binding, 2013 | Verify the current guideline before using it in store or marketing copy |
| 2 | Car App Library behavior of the keyboard while driving and the exact item counts | Read from `ConstraintManager` at runtime, test on the DHU |
| 3 | Car app quality page wording differs across cached versions (audio rules while driving). Only the navigation-related items quoted here were read | Re-read the live page at M4 |
| 4 | Material 3 duration token milliseconds | Not confirmed. Drawnway tokens are its own. Easing curves from the Material Components motion doc (search snippet) |
| 5 | Inter and Noto license text | Inter per BRAND, Noto CJK per search of the project's third-party notice. Open the LICENSE files when bundling |
| 6 | Vendor Chinese system fonts differ from Noto Sans CJK | Review on two devices (UX-A-17) |
| 7 | Speed sign style per country (Vienna, MUTCD, Canada's rectangle) | Table lives in the core data. Initial table: MUTCD for the US, Vienna elsewhere, Canada reviewed separately. Each country is to be checked |
| 8 | Thumb zones and controls side | General model only, no research opened. Setting exists because the right side depends on the car. A small user test is needed |
| 9 | Off-line and speeding thresholds, alert lead distances, faster-route thresholds | Defaults to tune in replay and test drives |
| 10 | Passenger override for typing while moving | Product and safety review. Without it a passenger cannot type either |
| 11 | Traffic opt-in as a card or a separate screen | Lawyer review (LEGAL-10) |
| 12 | Tunnel night mode | Not in v1 |
| 13 | Minimum Android version | To be set in the architecture docs |
| 14 | Reporting police or cameras is restricted in some countries | Legal review per country (LEGAL-07). The global switch and the camera note exist, a per-country hide is a decision for the maintainer |
| 15 | Voice reporting and spoken answers to "still there?" | Later (UX-16 in the old backlog) |

---

## 13. Sources

Verified means the page was read in this session. Search means only a search snippet was seen.

| Topic | URL | Status |
|---|---|---|
| Android for Cars, define user tasks, limit distraction | https://developer.android.com/design/ui/cars/guides/foundations/define-user-tasks | verified |
| Android for Cars, consider driving state | https://developer.android.com/design/ui/cars/guides/ux-requirements/driving-state | verified |
| Android for Cars, plan task flows (5 step limit) | https://developer.android.com/design/ui/cars/guides/ux-requirements/plan-task-flows | search |
| Template restrictions (5 templates, final template types, refresh, reset) | https://developer.android.com/training/cars/apps/library/template-restrictions | verified |
| Navigation apps design guide | https://developer.android.com/design/ui/cars/guides/app-types/navigation-apps | verified |
| Navigation template | https://developer.android.com/design/ui/cars/guides/templates/navigation-template | verified |
| Map and content template | https://developer.android.com/design/ui/cars/guides/templates/map-content-template | verified |
| Build a navigation app (manifest, permissions, metadata, alerts, audio, simulation) | https://developer.android.com/training/cars/apps/navigation | verified |
| Car app quality guidelines | https://developer.android.com/docs/quality-guidelines/car-app-quality | partially read, wording varies across versions |
| 48dp touch targets with 8dp spacing | https://support.google.com/accessibility/android/answer/7101858 | verified |
| Per-app language preferences | https://developer.android.com/guide/topics/resources/app-languages | verified |
| System bars and edge-to-edge | https://developer.android.com/design/ui/mobile/guides/foundations/system-bars | verified |
| NHTSA visual-manual driver distraction guidelines (2 s, 12 s) | https://www.transportation.gov/briefing-room/us-dot-releases-guidelines-minimize-vehicle-distractions and https://www.govinfo.gov/link/fr/78/24861 | search |
| Material motion easing values | https://github.com/material-components/material-components-android/blob/master/docs/theming/Motion.md | search |
| Material bidirectionality (mirroring) | https://m2.material.io/design/usability/bidirectionality.html | search |
| Compose auto-mirrored icons | https://developer.android.com/reference/kotlin/androidx/compose/material/icons/Icons.AutoMirrored | search |
| Noto CJK license (SIL OFL 1.1) | https://github.com/notofonts/noto-cjk | search |
| WCAG 2.1 contrast (1.4.3, 1.4.11) | https://www.w3.org/TR/WCAG21/ | not re-fetched, standard |
| Brand palette, type, icon and splash rules | brand proposal (maintainer's local notes) | read |
| Product design | `VISION.md`, `ARCHITECTURE.md`, `NAV-CORE.md` in this folder | read |
| Legacy fork backlog (maintainer's local notes) | not in this repository | read |
