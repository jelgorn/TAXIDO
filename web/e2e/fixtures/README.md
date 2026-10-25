# Offline map fixture

`countries.geojson` is a subset of Natural Earth 1:110m Admin 0 Countries, downloaded on 2026-10-26 from the [maintainer's GeoJSON](https://github.com/nvkelso/natural-earth-vector/blob/master/geojson/ne_110m_admin_0_countries.geojson). It retains the original geometry for SVK/CZE/AUT/HUN/POL/UKR/DEU/ROU/SVN/HRV and only name/code properties. [Natural Earth terms](https://www.naturalearthdata.com/about/terms-of-use/) place these geographic data in the public domain.

Used only by Playwright HTTP fixtures, never shipped in `public/` or the production application. A local MapLibre style draws simplified country boundaries, with an always-visible TEST MAP attribution. It contains no roads, routing, prices, vehicles or address claims. No remote tiles, glyphs or styles are used. The shared browser fixture blocks and fails unexpected external requests.
