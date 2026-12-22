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

The app does not show these values yet. A road route does not say which of its roads are urban,
rural or motorway. An estimated limit is never spoken and never starts the speeding warning.
