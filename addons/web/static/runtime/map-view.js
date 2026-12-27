(function () {
  "use strict";
  const runtime = window.jodooRuntime = window.jodooRuntime || {};
  const escapeHtml = runtime.escapeHtml || ((v) => String(v == null ? "" : v)
    .replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;").replace(/'/g, "&#39;"));

  /** Offline-only tile sources: the CSP forbids external image references. */
  const TILE_SOURCES = Object.freeze({
    none: ""
  });

  /** Parses the bounded WKT subset produced by the GEOMETRY field codec. */
  function parseWkt(text) {
    if (typeof text !== "string") return null;
    const m = /^\s*(SRID=\d+;\s*)?(POINT|LINESTRING|POLYGON|MULTIPOINT)\s*\((.*)\)\s*$/i.exec(text);
    if (!m) return null;
    const kind = m[2].toUpperCase();
    const nums = m[3].match(/[+-]?(?:\d+(?:\.\d*)?|\.\d+)(?:[eE][+-]?\d+)?/g);
    if (!nums || nums.length < 2 || nums.length > 4096) return null;
    const coords = [];
    for (let i = 0; i + 1 < nums.length; i += 2) {
      const x = Number(nums[i]), y = Number(nums[i + 1]);
      if (!Number.isFinite(x) || !Number.isFinite(y)) return null;
      coords.push([x, y]);
    }
    if (kind === "POINT") return { kind: "point", parts: [coords.slice(0, 1)] };
    if (kind === "MULTIPOINT") return { kind: "multipoint", parts: coords.map((p) => [p]) };
    if (kind === "LINESTRING") return { kind: "line", parts: [coords] };
    const rings = [];
    let ring = [];
    for (const c of coords) {
      ring.push(c);
      if (ring.length >= 4 && c[0] === ring[0][0] && c[1] === ring[0][1]) {
        rings.push(ring);
        ring = [];
      }
    }
    return rings.length ? { kind: "polygon", parts: rings } : null;
  }

  function geometryFromRecord(record, geoField, latField, lngField) {
    if (geoField && record[geoField] != null) return parseWkt(String(record[geoField]));
    if (latField && lngField && record[latField] != null && record[lngField] != null) {
      const lat = Number(record[latField]), lng = Number(record[lngField]);
      if (Number.isFinite(lat) && Number.isFinite(lng)) return { kind: "point", parts: [[[lng, lat]]] };
    }
    return null;
  }

  function projected(geom, bounds, width, height) {
    const pad = 24;
    const spanX = Math.max(1e-6, bounds.maxX - bounds.minX);
    const spanY = Math.max(1e-6, bounds.maxY - bounds.minY);
    const scale = Math.min((width - pad * 2) / spanX, (height - pad * 2) / spanY);
    const offX = (width - spanX * scale) / 2;
    const offY = (height - spanY * scale) / 2;
    const px = (c) => [offX + (c[0] - bounds.minX) * scale, height - offY - (c[1] - bounds.minY) * scale];
    const paths = [];
    for (const part of geom.parts) {
      if (!part || !part.length) continue;
      const points = part.map(px);
      let d = "M " + points[0][0].toFixed(2) + " " + points[0][1].toFixed(2);
      for (let i = 1; i < points.length; i++)
        d += " L " + points[i][0].toFixed(2) + " " + points[i][1].toFixed(2);
      if (geom.kind === "polygon") d += " Z";
      paths.push(d);
    }
    return { paths, center: px(geom.parts[0][0]) };
  }

  /** Odoo-style map view: offline SVG projection with a controlled tile allowlist. */
  class MapView extends runtime.ViewComponent {
    static get viewType() { return "map"; }
    static get template() { return "web.MapView"; }
    onMounted() { this.load(); }
    load() {
      const token = this.renderToken;
      this.refreshRecords(token).then(() => {
        if (token === this.renderToken) this.render();
      }).catch((e) => this.notify(e && e.message ? e.message : e, "error"));
    }
    mapOptions() {
      const arch = (this.ir && this.ir.arch) || "";
      const attr = (name, fallback) => {
        const m = new RegExp(name + '="([^"]*)"').exec(arch);
        return m ? m[1] : fallback;
      };
      return {
        geoField: attr("geo_field", Object.keys(this.fields).find((k) => (this.fields[k] || {}).type === "geometry") || ""),
        latField: attr("lat", ""),
        lngField: attr("lng", ""),
        nameField: attr("name_field", "name"),
        tileSource: attr("tile_source", "none"),
        defaultLat: Number(attr("default_lat", "0")) || 0,
        defaultLng: Number(attr("default_lng", "0")) || 0,
        defaultZoom: Number(attr("default_zoom", "2")) || 2
      };
    }
    geoLabel() {
      return this.mapOptions().geoField || "coordinates";
    }
    svgBodyHtml() {
      const opt = this.mapOptions();
      const records = (this.props.state && this.props.state.records) || [];
      const items = [];
      let minX = Infinity, minY = Infinity, maxX = -Infinity, maxY = -Infinity;
      for (const record of records) {
        const geom = geometryFromRecord(record, opt.geoField, opt.latField, opt.lngField);
        if (!geom) continue;
        for (const part of geom.parts) for (const c of part) {
          minX = Math.min(minX, c[0]); maxX = Math.max(maxX, c[0]);
          minY = Math.min(minY, c[1]); maxY = Math.max(maxY, c[1]);
        }
        items.push({ record, geom });
      }
      if (!items.length) {
        minX = opt.defaultLng - 1; maxX = opt.defaultLng + 1;
        minY = opt.defaultLat - 1; maxY = opt.defaultLat + 1;
      }
      const bounds = { minX, minY, maxX, maxY };
      const width = 640, height = 360;
      let svg = '<rect x="0" y="0" width="' + width + '" height="' + height
        + '" fill="var(--surface-alt)"/>';
      for (let x = 40; x < width; x += 80)
        svg += '<line x1="' + x + '" y1="0" x2="' + x + '" y2="' + height + '" stroke="var(--border)"/>';
      for (let y = 40; y < height; y += 80)
        svg += '<line x1="0" y1="' + y + '" x2="' + width + '" y2="' + y + '" stroke="var(--border)"/>';
      for (const item of items) {
        const shape = projected(item.geom, bounds, width, height);
        const fill = item.geom.kind === "polygon" ? "var(--odoo-purple-soft)" : "none";
        for (const d of shape.paths)
          svg += '<path d="' + escapeHtml(d) + '" fill="' + fill + '" stroke="var(--odoo-purple)" stroke-width="2"/>';
        if (item.geom.kind === "point" || item.geom.kind === "multipoint")
          svg += '<circle cx="' + shape.center[0].toFixed(2) + '" cy="' + shape.center[1].toFixed(2)
            + '" r="5" fill="var(--odoo-purple)"/>';
        const title = item.record[opt.nameField] || ("#" + item.record.id);
        svg += '<title>' + escapeHtml(title) + "</title>";
      }
      return runtime.markSafe(svg);
    }
    tileNoteHtml() {
      const opt = this.mapOptions();
      const tileUrl = TILE_SOURCES[opt.tileSource] || "";
      if (tileUrl)
        return runtime.markSafe('<p class="map-tiles" data-tile-source="' + escapeHtml(opt.tileSource)
          + '" data-tile-url="' + escapeHtml(tileUrl) + '">Tiles: ' + escapeHtml(opt.tileSource) + "</p>");
      return runtime.markSafe('<p class="map-tiles" data-tile-source="none">Offline map grid (no external tiles)</p>');
    }
  }

  /** Read-only geometry field component for list/form views. */
  class FieldGeometry extends runtime.FieldComponent {
    static get template() { return "web.FieldGeometry"; }
    static read(el) { return el.value; }
  }

  runtime.TILE_SOURCES = TILE_SOURCES;
  runtime.parseWkt = parseWkt;
  runtime.MapView = MapView;
  (runtime.fieldComponentRegistry || runtime.widgetRegistry).add("geometry", FieldGeometry);
  runtime.viewRegistry.add("map", MapView, { sequence: 80 });
})();
