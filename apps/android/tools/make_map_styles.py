#!/usr/bin/env python3
"""Writes the two styles of the driving map, day and night, from one description.

Run it after a change and commit both files: python3 -I apps/android/tools/make_map_styles.py

What the map is for decides how it looks. The route is violet, and nothing on the map is. Streets
stand out from the ground, and main roads are gold. By day the small streets fade as the map zooms
out, so that their grid does not compete with the route. A ramp is thinner than the road it leaves,
so that a fork reads as a fork. DrivingMapStyleTest holds the contrasts.

One font only. An offline map takes every character range of every font a style names, so a second
font would add hundreds of requests to each download.
"""

import json
from pathlib import Path

STYLES = Path(__file__).resolve().parents[1] / "app/src/main/assets/styles"

DAY = {
    "land": "#f6f7f5", "homes": "#f1f2f0", "works": "#eceef1", "care": "#fbe6e6", "learning": "#f6eed8",
    "wood": "#b9e2b6", "grass": "#c6e9c3", "sports": "#b4e3bf", "sand": "#f5ebcb", "farm": "#eef1de", "ice": "#f8fbfd",
    "water": "#8fcdf3", "water_name": "#2c6690",
    "building": "#e6e8ea", "building_edge": "#d3d7db", "runway": "#d9dee6",
    "service": "#d3d9df", "local": "#bfc8d2", "connecting": "#a9b5c2", "primary": "#f7cf6b", "highway": "#f2a93b",
    "service_edge": "#c0c8d0", "local_edge": "#a8b3bf", "connecting_edge": "#8d9bab",
    "primary_edge": "#d9a636", "highway_edge": "#c97f17",
    # The small roads seen from afar. A theme without these keeps one color at every zoom.
    "service_far": "#e6eaee", "local_far": "#dde2e7", "connecting_far": "#c9d1d9",
    "service_edge_far": "#d9dfe5", "local_edge_far": "#cfd6dd", "connecting_edge_far": "#b5bfca",
    "tunnel": "#e3e8ee", "path": "#b9a98c", "rail": "#a9b2be", "border": "#8f86a8",
    "street_text": "#22303f", "halo": "#ffffff", "arrow": "#6f7d8d", "place": "#22303f",
    "landmark": "#5a5f86",
}
NIGHT = {
    "land": "#0e1826", "homes": "#111d2d", "works": "#152133", "care": "#2a2030", "learning": "#232731",
    "wood": "#123a30", "grass": "#153f34", "sports": "#17453a", "sand": "#2a2c2e", "farm": "#13242a", "ice": "#22344a",
    "water": "#0b4a78", "water_name": "#7fb6dc",
    "building": "#1a283b", "building_edge": "#26374d", "runway": "#24344a",
    "service": "#2c3c52", "local": "#3a4d67", "connecting": "#536b89", "primary": "#6f5e38", "highway": "#7f5f28",
    "service_edge": "#08101a", "local_edge": "#08101a", "connecting_edge": "#08101a",
    "primary_edge": "#08101a", "highway_edge": "#08101a",
    "tunnel": "#26364a", "path": "#5c5a52", "rail": "#4a5a6e", "border": "#7d7599",
    "street_text": "#dbe5f0", "halo": "#0b1420", "arrow": "#a3b3c4", "place": "#dbe5f0",
    "landmark": "#b3b5dc",
}

# id, classes in the map data, first zoom, color name, width in dp at each zoom.
ROADS = [
    ("service-roads", ["service", "track"], 14, "service", [(14, 0.8), (16, 3), (18, 7), (20, 16)]),
    ("local-roads", ["minor"], 11, "local", [(11, 0.6), (14, 2.6), (16, 7), (18, 15), (20, 34)]),
    ("connecting-roads", ["secondary", "tertiary"], 8, "connecting", [(8, 0.6), (12, 2), (14, 4.6), (16, 10), (18, 20), (20, 44)]),
    ("primary-roads", ["primary"], 6, "primary", [(6, 0.7), (11, 2.2), (14, 6), (16, 12), (18, 23), (20, 50)]),
    ("highways", ["motorway", "trunk"], 4, "highway", [(4, 0.8), (8, 1.8), (11, 3.2), (14, 7), (16, 13), (18, 25), (20, 54)]),
]
EDGE = [(10, 0.4), (14, 0.8), (16, 1.2), (18, 1.8)]
RAMP_SHARE = 0.58
FADE = (13, 16)
LINES = ["==", "$type", "LineString"]
OPEN_AIR = ["!=", "brunnel", "tunnel"]
NAMED_ROADS = [name for _, names, _, _, _ in ROADS for name in names if name != "track"]
FONT = ["Noto Sans Regular"]


def zoomed(stops, curve=("linear",), value=lambda width: width):
    return ["interpolate", list(curve), ["zoom"], *[part for zoom, width in stops for part in (zoom, value(width))]]


def road_width(stops):
    def value(width):
        return ["case", ["==", ["get", "ramp"], 1], round(width * RAMP_SHARE, 2), width]

    return zoomed(stops, ("exponential", 1.4), value)


def width_at(stops, zoom):
    """The width of a road at a zoom between two of its stops. Zero before it is drawn."""
    if zoom < stops[0][0]:
        return 0
    for (z0, w0), (z1, w1) in zip(stops, stops[1:]):
        if zoom <= z1:
            return round(w0 + (w1 - w0) * (zoom - z0) / (z1 - z0), 2)
    return stops[-1][1]


def by_class(pick):
    """One value for each road class, for a layer that holds all of them."""
    cases = [part for road in ROADS for part in (road[1], pick(road))]
    return ["match", ["get", "class"], *cases, pick(ROADS[0])]


def any_road_width():
    def value(zoom):
        plain = by_class(lambda road: width_at(road[4], zoom))
        ramp = by_class(lambda road: round(width_at(road[4], zoom) * RAMP_SHARE, 2))
        return ["case", ["==", ["get", "ramp"], 1], ramp, plain]

    return ["interpolate", ["exponential", 1.4], ["zoom"], *[part for zoom in (12, 14, 16, 18, 20) for part in (zoom, value(zoom))]]


def layer(name, kind, source=None, minzoom=None, where=None, layout=None, paint=None, maxzoom=None):
    made = {"id": name, "type": kind}
    if source:
        made |= {"source": "basemap", "source-layer": source}
    for key, value in (("minzoom", minzoom), ("maxzoom", maxzoom), ("filter", where), ("layout", layout), ("paint", paint)):
        if value is not None:
            made[key] = value
    return made


def road_color(c, pick, edge=""):
    """A road color, from its far shade to its own over the zooms of FADE where the theme has far shades."""
    near = pick(lambda road: c[road[3] + edge])
    far = pick(lambda road: c.get(road[3] + edge + "_far", c[road[3] + edge]))
    return near if near == far else zoomed([(FADE[0], far), (FADE[1], near)])


def ground(c):
    def area(name, source, classes, color, minzoom, maxzoom=None):
        return layer(name, "fill", source, minzoom, ["in", "class", *classes], None, {"fill-color": c[color]}, maxzoom)

    return [
        layer("land", "background", paint={"background-color": c["land"]}),
        area("homes", "landuse", ["residential", "suburb", "neighbourhood"], "homes", 9),
        area("farms", "landcover", ["farmland"], "farm", 8),
        area("sand", "landcover", ["sand"], "sand", 7),
        area("ice", "landcover", ["ice"], "ice", 0),
        area("woods", "landcover", ["wood", "wetland"], "wood", 0),
        area("vegetation", "landcover", ["grass"], "grass", 0),
        area("sports", "landuse", ["pitch", "playground", "stadium", "cemetery"], "sports", 13),
        area("works", "landuse", ["industrial", "commercial", "retail", "railway", "garages"], "works", 11),
        area("care", "landuse", ["hospital"], "care", 12),
        area("learning", "landuse", ["school", "university", "college", "kindergarten", "library"], "learning", 13),
        layer("water", "fill", "water", 0, ["!=", "brunnel", "tunnel"], None, {"fill-color": c["water"]}),
        layer(
            "streams", "line", "waterway", 9, OPEN_AIR, {"line-cap": "round", "line-join": "round"},
            {"line-color": c["water"], "line-width": zoomed([(9, 0.6), (14, 2), (18, 7)])},
        ),
        layer(
            "runways", "line", "aeroway", 11, ["all", LINES, ["in", "class", "runway", "taxiway"]], None,
            {"line-color": c["runway"], "line-width": zoomed([(11, 2), (14, 9), (17, 44)], ("exponential", 1.5))},
        ),
        layer(
            "buildings", "fill", "building", 14, None, None,
            {
                "fill-color": c["building"], "fill-outline-color": c["building_edge"],
                "fill-opacity": zoomed([(14, 0), (15, 1)]),
            },
        ),
    ]


def roads(c):
    round_ends = {"line-cap": "round", "line-join": "round"}
    flat_ends = {"line-cap": "butt", "line-join": "round"}
    every = [name for road in ROADS for name in road[1]]
    # A road above another in rank is drawn over it where they meet.
    rank = by_class(lambda road: ROADS.index(road))
    color = road_color(c, by_class)
    edge_color = road_color(c, by_class, "_edge")
    tunnels = ["all", LINES, ["==", "brunnel", "tunnel"], ["in", "class", *every]]
    bridges = ["all", LINES, ["==", "brunnel", "bridge"], ["in", "class", *every]]
    made = [
        layer(
            "tunnel-sides", "line", "transportation", 12, tunnels, flat_ends | {"line-sort-key": rank},
            {
                "line-color": edge_color, "line-gap-width": any_road_width(), "line-width": zoomed(EDGE),
                "line-dasharray": [3, 2],
            },
        ),
        layer(
            "tunnels", "line", "transportation", 12, tunnels, flat_ends | {"line-sort-key": rank},
            {"line-color": c["tunnel"], "line-width": any_road_width()},
        ),
        layer(
            "paths", "line", "transportation", 15, ["all", LINES, OPEN_AIR, ["in", "class", "path"]], round_ends,
            {"line-color": c["path"], "line-width": zoomed([(15, 0.7), (18, 1.8)]), "line-dasharray": [1, 2]},
        ),
    ]
    for road in ROADS:
        name, classes, minzoom, _, stops = road
        shade = road_color(c, lambda pick, road=road: pick(road), "_edge")
        made.append(
            layer(
                f"{name}-edge", "line", "transportation", max(minzoom, 11), ["all", LINES, OPEN_AIR, ["in", "class", *classes]], flat_ends,
                {"line-color": shade, "line-gap-width": road_width(stops), "line-width": zoomed(EDGE)},
            )
        )
    made.append(
        layer(
            "rails", "line", "transportation", 12, ["all", LINES, OPEN_AIR, ["in", "class", "rail", "transit"]], None,
            {"line-color": c["rail"], "line-width": zoomed([(12, 0.7), (16, 1.6), (18, 3)])},
        )
    )
    for road in ROADS:
        name, classes, minzoom, _, stops = road
        shade = road_color(c, lambda pick, road=road: pick(road))
        made.append(
            layer(
                name, "line", "transportation", minzoom, ["all", LINES, OPEN_AIR, ["in", "class", *classes]], round_ends,
                {"line-color": shade, "line-width": road_width(stops)},
            )
        )
    return made + [
        layer(
            "bridge-sides", "line", "transportation", 14, bridges, flat_ends | {"line-sort-key": rank},
            {"line-color": edge_color, "line-gap-width": any_road_width(), "line-width": zoomed([(14, 1), (16, 1.8), (18, 2.6)])},
        ),
        layer(
            "bridges", "line", "transportation", 14, bridges, round_ends | {"line-sort-key": rank},
            {"line-color": color, "line-width": any_road_width()},
        ),
        layer(
            "borders", "line", "boundary", 0, ["all", ["<=", "admin_level", 4], ["!=", "maritime", 1]], {"line-join": "round"},
            {"line-color": c["border"], "line-width": zoomed([(3, 0.6), (10, 1.6)]), "line-dasharray": [4, 2], "line-opacity": 0.7},
        ),
    ]


def names(c):
    def written(color, width=1.6):
        return {"text-color": c[color], "text-halo-color": c["halo"], "text-halo-width": width}

    def place(name, classes, minzoom, maxzoom, sizes, extra=None):
        layout = {
            "text-font": FONT, "text-field": ["get", "name"], "text-max-width": 8,
            "symbol-sort-key": ["coalesce", ["get", "rank"], 20], "text-size": zoomed(sizes),
        }
        return layer(
            name, "symbol", "place", minzoom, ["all", ["has", "name"], ["in", "class", *classes]],
            layout | (extra or {}), written("place", 1.8), maxzoom,
        )

    spaced = {"text-transform": "uppercase", "text-letter-spacing": 0.12}
    arrow = ["case", ["==", ["get", "oneway"], -1], "\u2190", "\u2192"]
    return [
        layer(
            "one-way", "symbol", "transportation", 16,
            ["all", LINES, ["in", "oneway", 1, -1], ["in", "class", *NAMED_ROADS]],
            {
                "symbol-placement": "line", "symbol-spacing": 110, "text-font": FONT, "text-field": arrow,
                "text-size": zoomed([(16, 15), (19, 24)]), "text-keep-upright": False, "text-rotation-alignment": "map",
                "text-allow-overlap": False, "text-padding": 12,
            },
            {"text-color": c["arrow"], "text-opacity": 0.9},
        ),
        layer(
            "water-names", "symbol", "water_name", 9, ["has", "name"],
            {"text-font": FONT, "text-field": ["get", "name"], "text-size": 13, "text-max-width": 7, "text-letter-spacing": 0.08},
            written("water_name", 1.2),
        ),
        layer(
            "river-names", "symbol", "waterway", 13, ["all", ["has", "name"], OPEN_AIR],
            {
                "text-font": FONT, "text-field": ["get", "name"], "symbol-placement": "line", "symbol-spacing": 400,
                "text-size": 12, "text-letter-spacing": 0.08,
            },
            written("water_name", 1.2),
        ),
        layer(
            "landmarks", "symbol", "poi", 15,
            ["all", ["has", "name"], ["in", "class", "hospital", "railway", "stadium", "college", "museum", "castle"], ["<=", "rank", 12]],
            {
                "text-font": FONT, "text-field": ["get", "name"], "text-size": 11.5, "text-max-width": 8,
                "text-padding": 14, "symbol-sort-key": ["coalesce", ["get", "rank"], 20],
            },
            written("landmark"),
        ),
        layer(
            "road-names", "symbol", "transportation_name", 13, ["all", ["has", "name"], ["in", "class", *NAMED_ROADS]],
            {
                "text-font": FONT, "text-field": ["get", "name"], "symbol-placement": "line",
                "text-size": ["interpolate", ["linear"], ["zoom"], 13, by_rank(12, 11), 16, by_rank(15.5, 13.5), 19, by_rank(19, 17)],
                "symbol-spacing": 280, "text-letter-spacing": 0.02,
                "symbol-sort-key": by_rank(0, 1),
            },
            written("street_text", 1.8),
        ),
        layer(
            "road-numbers", "symbol", "transportation_name", 8,
            ["all", ["has", "ref"], ["<=", "ref_length", 8], ["in", "class", "motorway", "trunk", "primary"]],
            {
                "text-font": FONT, "text-field": ["get", "ref"], "symbol-placement": "line", "symbol-spacing": 420,
                "text-size": 11, "text-rotation-alignment": "viewport", "text-pitch-alignment": "viewport",
                "icon-image": "dw-road-number", "icon-text-fit": "both", "icon-text-fit-padding": [2, 5, 2, 5],
                "icon-rotation-alignment": "viewport", "icon-pitch-alignment": "viewport", "text-padding": 20,
            },
            {"text-color": "#ffffff"},
        ),
        place("districts", ["suburb", "neighbourhood", "quarter"], 12, 16, [(12, 11), (15, 13)], spaced),
        place("places", ["country", "state", "city", "town", "village"], None, None, [(3, 12), (8, 15), (13, 19)]),
    ]


def by_rank(main, other):
    return ["match", ["get", "class"], ["motorway", "trunk", "primary", "secondary"], main, other]


def style(theme, colors):
    return {
        "version": 8,
        "name": f"Drawnway {theme}",
        "glyphs": "https://tiles.openfreemap.org/fonts/{fontstack}/{range}.pbf",
        "sources": {"basemap": {"type": "vector", "url": "https://tiles.openfreemap.org/planet"}},
        # Raised buildings are scenery: strong light would turn their sides nearly black.
        "light": {"anchor": "viewport", "color": "#ffffff", "intensity": 0.18},
        "layers": ground(colors) + roads(colors) + names(colors),
    }


if __name__ == "__main__":
    for theme, colors in (("day", DAY), ("night", NIGHT)):
        text = json.dumps(style(theme, colors), indent=2, ensure_ascii=False)
        (STYLES / f"driving-{theme}.json").write_text(text + "\n", encoding="utf-8")
