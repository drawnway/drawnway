# Plate restriction rules

Version 1, 2026-12-22.

One JSON file holds the rules of every city. The app downloads it, and checks the open route
against it when a licence plate is typed. Only the last digit anywhere in the plate is used,
on the device.

```json
{
  "version": 1,
  "zones": [
    {
      "id": "xx-centre",
      "name": "Example City centre",
      "country": "XX",
      "source": "https://example.org/the-rule",
      "valid_from": "2027-01-01",
      "valid_until": "2027-12-31",
      "utc_offset_min": -180,
      "precision": "coarse",
      "vehicles": ["car", "truck"],
      "polygon": [[0.0, 0.0], [0.0, 0.1], [0.1, 0.1], [0.1, 0.0]],
      "windows": [{"weekday": "mon", "start_min": 420, "end_min": 600}],
      "digits": {"mon": [1, 2]},
      "suspended": [{"from": "2027-07-01", "until": "2027-07-31"}],
      "holidays": ["2027-05-01"]
    }
  ]
}
```

## The file

| Field | Rule |
|---|---|
| `version` | The number `1`. A file of another version is refused |
| `zones` | List of at most 500 zones |

A file is at most 2 MiB. A file that is not JSON, lacks one of these two fields or is over a
limit is refused as a whole.

## A zone

One zone is one rule: an area, its hours, its digits and the vehicles it holds for.

| Field | Required | Rule |
|---|---|---|
| `id` | yes | 1 to 80 characters, unique in the file. Of two zones with one id the first readable one is kept |
| `name` | yes | Shown to the driver. It cannot be blank. Cut at 120 characters |
| `country` | yes | Two capital letters, ISO 3166-1 |
| `source` | yes | Where the rule is published. It cannot be empty |
| `valid_from`, `valid_until` | yes | `YYYY-MM-DD`, local. Both days are included |
| `utc_offset_min` | yes | Local time as minutes from UTC, -720 to 840. There is no daylight saving rule |
| `polygon` | yes | 3 to 500 `[lat, lon]` pairs, WGS 84. The last point joins the first. It cannot cross the 180th meridian |
| `windows` | yes | 1 to 32 windows, see below |
| `digits` | yes | For each weekday, the restricted last digits, 0 to 9. A day that is left out restricts none |
| `suspended` | yes | At most 64 `{"from", "until"}` ranges of days with no rule. May be empty |
| `holidays` | yes | At most 400 days with no rule. May be empty |
| `precision` | no | `"coarse"` when the polygon is a rough drawing. The warning then says "about" |
| `vehicles` | no | At most 16 kinds of vehicle the zone holds for, see below |

Weekdays are `mon`, `tue`, `wed`, `thu`, `fri`, `sat` and `sun`.

A window is `{"weekday", "start_min", "end_min"}`, in minutes of the local day. `start_min` is
0 to 1439 and `end_min` 0 to 1440, and the two differ. The first minute is included and the last
is not. An `end_min` below `start_min` is on the next day, and the window belongs to the day it
starts on.

A zone that breaks one of these rules is left out, and the rest of the file is used. Fields that
are not listed here are ignored.

## Vehicles

| Name | The driver has |
|---|---|
| `car` | A car. Also a large vehicle of up to 3.5 t |
| `motorcycle` | A motorcycle |
| `scooter` | A scooter |
| `truck` | A large vehicle over 3.5 t |

- With no `vehicles` field the zone holds for every kind.
- Each kind matches its own name only. `motorcycle` does not include `scooter`, and `car` does
  not include `truck`. List every kind the rule holds for.
- A city that exempts motorcycles and scooters is written as `["car", "truck"]`.
- A name the app does not know is ignored. A list with no known name, or an empty list, holds
  for nobody.
- A value that is not a list of text, `null` included, leaves the zone out, as does a list over
  the limit.
- Different hours or digits for one kind, such as trucks, need a second zone with its own `id`.
- A zone restricts by plate digit, also for trucks. A driver with no plate typed is not warned.

An app from before this field ignores it, and applies the zone to every vehicle.
