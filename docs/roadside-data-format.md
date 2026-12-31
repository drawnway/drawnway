# Roadside data files

Version 4, 2026-12-24.

One file per Web Mercator tile at zoom 7. UTF-8 text, one point per line:

```text
kind,lat,lon,limit,country[,zone|heading]
```

| Field | Rule |
|---|---|
| `kind` | One letter, see below. The app skips a line of a kind it does not know |
| `lat`, `lon` | Decimal degrees, WGS 84 |
| `limit` | km/h as a number, or with `mph`. Empty when unknown. 1 to 200 km/h |
| `country` | Two letter ISO 3166-1 code |
| `zone` | Sixth field of `a` and `z`. 1 to 32 of `A-Z a-z 0-9 - _` |
| `heading` | Sixth field of `c` and `r`, optional. The direction of travel the camera watches, whole degrees clockwise from north, 0 to 359 |

| Kind | Meaning | Since |
|---|---|---|
| `c` | Speed camera | 1 |
| `s` | Traffic signal | 1 |
| `r` | Red light camera | 2 |
| `a` | Start of an average speed zone. `limit` is the average allowed | 2 |
| `z` | End of an average speed zone | 2 |
| `b` | Speed bump: any raised traffic calming on the road. `limit` is ignored | 3 |
| `x` | Level crossing of a railway or tram line. `limit` is ignored | 3 |

Versions 2 and 3 only add kinds. An app that reads an older version skips the new lines.
Version 4 adds `heading`. A file without it is read as before, and an older app ignores it.

## Heading

The app does not tell of a camera on a pass more than 135 degrees from its `heading`. A camera
with no `heading` is told of both ways. Write it only when the map says one way:

- It is the bearing from the `from` node of an enforcement relation, `maxspeed` or
  `traffic_signals`, to its `device`, or to `to` when `from` is closer than 20 m to the device.
- Leave it out when the relations of a device disagree by more than 45 degrees.
- The `direction` tag of a node is not used. It says where the lens points, which may be toward
  the traffic or along with it.

## Zones

The start and the end of a zone carry the same `zone` value, in any tile. Write the OSM
relation id. A zone enforced in both directions is two relations, so two ids. For a two way
relation that is mapped once, write a second pair with start and end swapped and another id.
The app pairs a start with an end that lies after it on the route, within 50 km. A start with
no end on the route stops after 20 km. A line of kind `a` or `z` with no valid `zone` is skipped.

## OSM filters

The relations are described on
[Relation:enforcement](https://wiki.openstreetmap.org/wiki/Relation:enforcement).

```sh
osmium tags-filter planet.osm.pbf \
  n/highway=speed_camera n/highway=traffic_signals \
  n/traffic_calming=bump,hump,table,cushion,mini_bumps \
  n/railway=level_crossing,tram_level_crossing \
  r/enforcement=traffic_signals r/enforcement=average_speed r/enforcement=maxspeed \
  -o roadside.osm.pbf
```

`osmium tags-filter` also keeps the members of the relations it keeps.

| Kind | Source |
|---|---|
| `r` | The `device` node of a relation with `type=enforcement` and `enforcement=traffic_signals`. Also a `highway=speed_camera` node tagged `enforcement=traffic_signals`, `camera:type=red_light` or `speed_camera=red_light` |
| `c` | Any other `highway=speed_camera` node. A red light camera with its own `maxspeed` is written twice, as `c` and as `r` |
| `a` | The `from` node of a relation with `enforcement=average_speed`. `limit` is the `maxspeed` of the relation |
| `z` | The `to` node of the same relation |
| `b` | A node tagged `traffic_calming` with `bump`, `hump`, `table`, `cushion` or `mini_bumps` |
| `x` | A node tagged `railway=level_crossing` or `railway=tram_level_crossing` |

The wiki documents red light cameras through the relation. The three node tags are accepted
because some mappers use them.

A relation with no `from` or no `to` node is left out. The app does not read `section` or
`device` members of an average speed relation.

## Closed roads

The roads that close to cars at some hours are in files of their own, under `closed/`, for the
same tiles. `closed/tiles.txt` lists the tiles that have a file, one `x/y` a line. A tile that is
not listed has no such road.

`closed/{x}/{y}.json` is `{"elements":[...]}` in the form Overpass answers in. Each element is a
way with its `id`, its `geometry` and the tags the app reads: `name`, `oneway`, the access tags
(`access`, `vehicle`, `motor_vehicle`, `motorcar`, `motorcycle`, `moped`, `hgv`) and those with
`:conditional`, such as `motor_vehicle:conditional=no @ (Su 07:00-17:00)`. Days of the
week, hours, months, dates and `sunset-sunrise` are read. A closing that cannot be read, such as one
for snow or for school holidays, is named to the driver when a route is checked.

The app keeps these files on the device: for the routes checked, for the area of a drive with no
route, and for the whole of each region downloaded. They are asked for again after 7 days, and
the old ones serve while there is no network. With no list or no file the app says that the
hours were not checked, and never that there is no closure.

## Places that flood

The places that flood in heavy rain are under `flood/`, for the same tiles, with a folder for each
source. `flood/tiles.txt` lists the files, one `source/x/y` a line, such as `osm/47/72`. The
sources are apart because their licences do not mix: `osm` is under the ODbL and `geosampa`, the
flood map of the city of São Paulo, under CC BY-SA 4.0.

`flood/{source}/{x}/{y}.json` holds the `name`, `site`, `licence` and `date` of the source, and
`lines` for the roads and `areas` for the outlines that flood, each a list of `[lat, lon]`. At
least one of the two is there. An outline has at most 500 corners. The app shows the name and the date where it tells of a place.

They are asked for only when the forecast for the route, or for where the driver is on a drive with no route, gives heavy rain or a storm, or an official
flood warning holds on it, for the tiles of that part, and kept for 7 days. With no file, nothing is
said about flooding.

## Without the files

When a file is missing the app asks an Overpass service about the route. That answer covers
speed cameras, traffic signals, red light cameras and the way the cameras look. It has no average speed zones, speed
bumps or level crossings.
