# Glossary

The words of the project and what each means here. The code uses these names, so a class, a field
or a comment that means one of them is called by it. One word has one meaning.

## The way to drive

| Word | Meaning | In the code |
|---|---|---|
| **line** | The positions of a way to drive, in order. It is kept exactly as it was drawn. | `Polyline` |
| **route** | A line with what is known along it: its maneuvers, stops and speed limits. | `Route` |
| **drawn route** | A route someone drew, recorded or brought in a file. It is never swapped for another. | `RouteKind::Drawn` |
| **calculated route** | A route a routing engine answered with. | `RouteKind::Calculated` |
| **leg** | The part of a route between two stops, or between a stop and an end. | |
| **stop** | A place on the way where the driver wants to be. The trip goes on after it. | `NavEvent::StopReached` |
| **maneuver** | One thing to do at one place of the route: a turn, a fork, a roundabout. | `Maneuver` |
| **along** | A distance in meters from the start of the line, measured on the line. | `Meters` |
| **lateral** | How far a position is from the line, to its side. | `Projection::lateral` |

## The trip

| Word | Meaning | In the code |
|---|---|---|
| **trip** | One drive of one route, from start to arrival or stop. | `Trip` |
| **free drive** | Driving with no route. Alerts still work. | `FreeDrive` |
| **fix** | One position from the receiver: where, how accurate, how fast, which way and when. It is raw: a place on the route worked out from it is not a fix. | `Fix`, `LocationFix` |
| **match** | Finding where on the route a fix is. | `match_fix` |
| **drive state** | What there is to show of the trip after a step. It is worked out from fixes and is not one. | `DriveState` |
| **deviation** | Whether the driver is on the route: on it, leaving it, or off it. | `Deviation` |
| **off the route** | A deviation that lasted long enough to be told. | `NavEvent::OffRoute` |
| **way back** | The way to drive from off the route to the route again. The route itself does not change. | `way_back` |
| **arrival** | The end of the route is reached. It is told once and ends the trip. A stop is not an arrival. | `Event::Arrived` |
| **alert** | Something on the road ahead to warn of: a camera, a hazard, a mark of the driver's own. | `RoadAhead` in the app |

## The core and the platform

| Word | Meaning | In the code |
|---|---|---|
| **core** | The Rust workspace in `core/`. It decides. It reads no clock, file or network. | |
| **platform** | The app around the core, such as the Android one. It carries out what the core decides. | |
| **input** | Something that happened, told to the core: a fix, a tap, an answer from the network. | `Input` |
| **step** | One input going through the core. | `step` |
| **event** | Something that happened once in a step, which a drive state cannot show. | `Event` |
| **effect** | Work the platform must do, asked for as data: say this sentence, stop saying it. | `Effect` |
| **output** | The events and effects of one step. None may be dropped. | `Output` |
| **load** | The number of an open route. An answer that comes with an old one is about another route and is refused. | `load` |

## What is on the way

| Word | Meaning | In the code |
|---|---|---|
| **forbidden stretch** | A part of the route where the law lets no car through. It must have a way around before the start, when there is one. | `isForbidden` in the app |
| **avoided** | A street, place or area on the driver's own list. The app asks about it and never decides. | `RefusedEntry`, `RefusedPlace` |
| **closed** | A road that no car may enter now, by its hours or by a closure. | `CLOSED_NOW` |
