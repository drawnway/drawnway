# Default speed limits

`core/crates/dw-route/data/default-limits.csv` holds the limit for a car where no sign says
otherwise, per country, for urban roads, rural roads and motorways.

Source: the OpenStreetMap wiki page
[Default speed limits](https://wiki.openstreetmap.org/wiki/Default_speed_limits), read on
2026-12-22. Wiki text is available under
[CC BY-SA 2.0](https://creativecommons.org/licenses/by-sa/2.0/). See also
[osm-legal-default-speeds](https://github.com/westnordost/osm-legal-default-speeds), which
reads the same table.

The wiki has more road types than three. Where it lists several urban values, the table takes
one in the middle, such as the collector street in Brazil. A country with no national value
has no row.

The app shows the limit of the road while a route is driven. A limit tagged in the map comes
first. Where the map has none, the value of this table is shown as an estimate, with a "~" and a
dashed ring. The route service says the country and the kind of each road: a motorway is
`motorway`, and any other road is urban above a road density of 8 (on a scale of 0 to 15, the
split the service itself uses) and rural otherwise. Ramps, service roads and ferries get no
estimate. An estimated limit is never spoken and never starts the speeding warning. The warning
still uses only the speed the driver chose.
