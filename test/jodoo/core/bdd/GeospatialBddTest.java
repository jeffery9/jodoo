package jodoo.core.bdd;

import jodoo.core.geo.GeocodingService;
import jodoo.core.geo.GeoGeometry;
import jodoo.core.geo.MapView;
import jodoo.core.geo.SpatialIndex;
import jodoo.core.geo.SpatialOps;
import jodoo.core.geo.WktGeoJson;
import jodoo.core.http.RegistryPresets;
import jodoo.core.integration.Neutralization;
import jodoo.core.ir.AclDefs;
import jodoo.core.ir.IrDefs;
import jodoo.core.ir.ViewService;
import jodoo.core.message.DeliveryReceipt;
import jodoo.core.message.MessageService;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.MetaModel;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.RegistryManager;
import jodoo.core.orm.CsvService;
import jodoo.core.orm.Env;
import jodoo.core.orm.EnvRecordOps;
import jodoo.core.orm.Query;
import jodoo.core.orm.XmlIds;
import jodoo.core.res.GroupService;
import jodoo.core.res.ResDefs;
import jodoo.core.store.ConnectionPool;
import jodoo.core.store.JdbcStore;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.PoolConfig;
import jodoo.core.store.Store;
import jodoo.core.runtime.FakeJdbc;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** 1:1 implementation of features/geospatial.feature. */
public class GeospatialBddTest {
    private static final String PLACE = "geo.place";
    private static final String CANDIDATE_PREFIX =
            "SELECT id FROM jodoo_record WHERE model=? AND (1=1 /*cand*/)";

    private static RegistryManager manager() {
        return new RegistryManager(Fixtures.tinyModels());
    }

    private static ModelDef placeModel() {
        return ModelDef.define("demo", PLACE)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("location", FieldType.GEOMETRY)
                        .geometryType("POINT").build())
                .field(FieldDef.of("area", FieldType.GEOMETRY)
                        .geometryType("POLYGON").build())
                .build();
    }

    private static void seedPlaces(Env env) throws Exception {
        env.create(PLACE, Map.of("name", "Central", "location", "POINT (10 10)",
                "area", "POLYGON ((0 0, 20 0, 20 20, 0 20, 0 0))"));
        env.create(PLACE, Map.of("name", "Far", "location", "POINT (170 80)",
                "area", "POLYGON ((160 70, 175 70, 175 85, 160 85, 160 70))"));
    }

    @Test("Given WKT and GeoJSON representations of points, lines and polygons; when valid geometries are parsed and serialized; then canonical WKT and GeoJSON round-trip with explicit SRID and hostile coordinates, unclosed rings, oversized payloads and SRID mismatches are rejected")
    public void codecsRoundTripAndRejectHostileInput() {
        GeoGeometry point = GeoGeometry.parse("SRID=4326;POINT (10.5 -20.25)");
        eq(point.type(), GeoGeometry.Type.POINT);
        numEq(point.srid(), 4326);
        eq(point.toWkt(), "POINT (10.5 -20.25)");
        eq(GeoGeometry.parse(WktGeoJson.toGeoJson(point)), point);
        eq(GeoGeometry.parse(point.toWkt(true)), point);

        GeoGeometry line = GeoGeometry.parse("LINESTRING (0 0, 1 1, 2 0)");
        eq(line.type(), GeoGeometry.Type.LINESTRING);
        eq(GeoGeometry.parse(line.toGeoJson()), line);
        GeoGeometry poly = GeoGeometry.parse(
                "POLYGON ((0 0, 10 0, 10 10, 0 10, 0 0), (2 2, 4 2, 4 4, 2 4, 2 2))");
        eq(GeoGeometry.parse(poly.toGeoJson()), poly);
        numEq(SpatialOps.DEFAULT.area(poly) > 0 ? 1 : 0, 1);
        numEq(SpatialOps.DEFAULT.length(line) > 0 ? 1 : 0, 1);
        GeoGeometry multi = GeoGeometry.parse("MULTIPOINT ((1 2), (3 4))");
        eq(multi.type(), GeoGeometry.Type.MULTIPOINT);
        eq(GeoGeometry.parse(multi.toGeoJson()), multi);

        for (String bad : List.of("POINT (NaN 0)", "POINT (Infinity 0)", "POINT (200 0)",
                "POINT (0 95)", "POLYGON ((0 0, 1 0, 1 1, 0 1))", "POINT (1 2) EXTRA",
                "SRID=9999999;POINT (1 2)", "GEOMETRYCOLLECTION (POINT (1 2))")) {
            Throwable t = throwsOf(IllegalArgumentException.class, () -> GeoGeometry.parse(bad));
            notNull(t);
        }
        throwsOf(IllegalArgumentException.class, () -> GeoGeometry.parse("POINT (1 2)", 3857));
        throwsOf(IllegalArgumentException.class,
                () -> GeoGeometry.parse("{\"type\":\"Point\",\"crs\":\"EPSG:3857\",\"coordinates\":[1,2]}"));
        throwsOf(IllegalArgumentException.class, () -> GeoGeometry.parse("POINT (" + "1 ".repeat(8192) + ")"));
        FieldDef pointField = FieldDef.of("loc", FieldType.GEOMETRY).geometryType("POINT").build();
        throwsOf(IllegalArgumentException.class, () -> GeoGeometry.parse("LINESTRING (0 0, 1 1)", pointField));
    }

    @Test("Given a model with GEOMETRY fields and records in MemoryStore and JDBC stores; when searches use geo_intersects, geo_within, geo_contains and geo_distance_lt domains; then exact Java predicates agree on both stores and JDBC candidate bounds narrow the query with bound bbox parameters and never push LIMIT")
    public void spatialDomainsAndJdbcCandidateBounds() throws Exception {
        RegistryManager mgr = manager();
        mgr.addDeclaration(placeModel());
        String name = "geo-spatial-domains";
        FakeJdbc.Database db = FakeJdbc.db(FakeJdbc.url(name));
        try (ConnectionPool pool = new ConnectionPool(FakeJdbc.url(name), "", "",
                PoolConfig.builder().minIdle(1).maxSize(3).evictionPeriodMs(0).build())) {
            MemoryStore memStore = new MemoryStore();
            Store jdbcStore = new JdbcStore(pool);
            SpatialIndex.reset(memStore);
            SpatialIndex.reset(jdbcStore);
            Env mem = Env.bootstrap(mgr.current(), memStore);
            Env jdbc = Env.bootstrap(mgr.current(), jdbcStore);
            seedPlaces(mem);
            seedPlaces(jdbc);
            SpatialIndex.of(memStore, mgr.current()).rebuild(mem);
            SpatialIndex.of(jdbcStore, mgr.current()).rebuild(jdbc);

            List<List<Object>> domains = List.of(
                    List.of(List.of("location", "geo_intersects",
                            "POLYGON ((5 5, 15 5, 15 15, 5 15, 5 5))")),
                    List.of(List.of("location", "geo_within",
                            "POLYGON ((0 0, 20 0, 20 20, 0 20, 0 0))")),
                    List.of(List.of("area", "geo_contains", "POINT (10 10)")),
                    List.of(List.of("location", "geo_distance_lt", List.of("POINT (10 10)", 5000))),
                    List.of(List.of("location", "geo_distance_gt", List.of("POINT (10 10)", 5000))),
                    List.of(List.of("location", "geo_intersects",
                            "SRID=3857;POINT (10 10)")));
            for (int i = 0; i < domains.size() - 1; i++) {
                List<Object> domain = domains.get(i);
                List<Integer> expected = mem.search(PLACE, domain);
                eq("domain " + i + " matches memory", jdbc.search(PLACE, domain), expected);
                eq("count " + i + " matches memory",
                        jdbc.searchCount(PLACE, Query.of().domain(domain)), expected.size());
            }
            Throwable sridErr = throwsOf(IllegalArgumentException.class,
                    () -> mem.search(PLACE, domains.get(domains.size() - 1)));
            isTrue(String.valueOf(sridErr.getMessage()).contains("SRID mismatch"));

            db.calls().clear();
            jdbc.search(PLACE, Query.of().domain(domains.get(0)).limit(1));
            List<FakeJdbc.SqlCall> candidates = new ArrayList<>();
            for (FakeJdbc.SqlCall c : db.calls())
                if (c.sql().startsWith(CANDIDATE_PREFIX)) candidates.add(c);
            size("one candidate query for spatial search", candidates, 1);
            String sql = candidates.get(0).sql();
            isTrue("bbox predicate is parameterised", sql.contains("::double precision")
                    && candidates.get(0).binds("location__maxx")
                    && !sql.contains("10.5"));
            isTrue("spatial candidates never push LIMIT", !sql.contains("LIMIT ?"));
        }
    }

    @Test("Given geometry records created through Env with spatial index maintenance; when a transaction fails and rolls back, and a restricted user reads a masked geometry field; then the spatial index matches the restored rows and ACL and dynamic field masking are enforced")
    public void undoCommitAclAndMasking() throws Exception {
        RegistryManager mgr = RegistryPresets.withResModels(Fixtures.resCompatibleModels());
        mgr.addDeclaration(ModelDef.define("demo", PLACE)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("location", FieldType.GEOMETRY)
                        .geometryType("POINT").mask("partial", "base.group_geo_reveal").build())
                .build());
        Store store = new MemoryStore();
        SpatialIndex.reset(store);
        new MetaAdmin(mgr, store, EnvRecordOps.factory(mgr, store));
        Env root = new Env(mgr.current(), store);
        GroupService.sync(root);
        int revealGroup = BddSupport.resGroup(root, "Geo Reveal", null);
        XmlIds.register(root, "base", "group_geo_reveal", ResDefs.RES_GROUPS, revealGroup, true);
        int company = BddSupport.resCompany(root, "Acme", BddSupport.resCurrency(root, "USD", "$"));
        int revealedUid = BddSupport.resUser(root, "geo_alice", "Alice", company, List.of(revealGroup));
        int plainUid = BddSupport.resUser(root, "geo_bob", "Bob", company, List.of());
        root.create(AclDefs.IR_MODEL_ACCESS, Map.of(
                "name", "access " + PLACE, "model_id", BddSupport.modelId(root, PLACE),
                "perm_read", true, "perm_create", true, "perm_write", true, "active", true));

        int id = root.create(PLACE, Map.of("name", "Origin", "location", "POINT (1 2)"));
        SpatialIndex index = SpatialIndex.of(store, mgr.current());
        eq(index.candidates(PLACE, "location", new GeoGeometry.Bbox(0, 0, 5, 5)), java.util.Set.of(id));
        Throwable rolled = throwsOf(IllegalStateException.class, () -> root.inTransaction(() -> {
            root.write(PLACE, List.of(id), Map.of("location", "POINT (100 10)"));
            root.create(PLACE, Map.of("name", "Temp", "location", "POINT (3 4)"));
            throw new IllegalStateException("force rollback");
        }));
        eq(rolled.getMessage(), "force rollback");
        eq(root.read(PLACE, id, "location"), "POINT (1 2)");
        eq(index.candidates(PLACE, "location", new GeoGeometry.Bbox(0, 0, 5, 5)), java.util.Set.of(id));
        eq(index.candidates(PLACE, "location", new GeoGeometry.Bbox(90, 0, 110, 20)),
                java.util.Set.of());

        Env restricted = new Env(mgr.current(), store, plainUid, new jodoo.core.ir.AclService());
        Env privileged = new Env(mgr.current(), store, revealedUid, new jodoo.core.ir.AclService());
        Object masked = restricted.read(PLACE, id, "location");
        isFalse(String.valueOf(masked).contains("POINT (1 2)"));
        eq(privileged.read(PLACE, id, "location"), "POINT (1 2)");
        String csv = CsvService.exportCsv(restricted, PLACE, List.of(id), List.of("name", "location"), ',');
        isFalse(csv.contains("POINT (1 2)"), csv);
        eq(store.get(PLACE, id).get("location__maxx"), 1.0);
    }

    @Test("Given a map view arch with geo_field and named tile source; when valid and hostile arch attributes are validated; then only allowlisted named sources pass and external URLs or invalid coordinates are rejected")
    public void mapArchAndTileAllowlist() {
        isTrue(IrDefs.VIEW_TYPES.contains("map"));
        eq(MapView.tileUrl("none"), "");
        isTrue(MapView.tileUrl("osm").startsWith("https://"));
        isNull(MapView.tileUrl("https://evil.example/tiles/{z}.png"));
        ViewService.validateArch(
                "<map geo_field=\"location\" tile_source=\"none\" default_lat=\"10\" "
                        + "default_lng=\"20\" default_zoom=\"4\"/>", "map", false);
        for (String bad : List.of(
                "<map tile_source=\"https://evil.example/tile.png\"/>",
                "<map tile_source=\"osm\" default_zoom=\"99\"/>",
                "<map default_lat=\"120\"/>",
                "<map geo_field=\"bad.field\"/>",
                "<form/>")) {
            Throwable t = throwsOf(IllegalArgumentException.class,
                    () -> ViewService.validateArch(bad, "map", false));
            notNull(t);
        }
    }

    @Test("Given a scripted geocoding channel registered with the message service; when addresses are geocoded and coordinates are reverse geocoded; then each call is audited through message receipts and neutralized databases block both directions before any channel call")
    public void geocodingUsesR33AndR34() throws Exception {
        RegistryManager mgr = RegistryPresets.withResModels(Fixtures.resCompatibleModels());
        Store store = new MemoryStore();
        new MetaAdmin(mgr, store, EnvRecordOps.factory(mgr, store));
        Env root = new Env(mgr.current(), store);
        MessageService messages = new MessageService(0, 0);
        GeocodingService geocoding = new GeocodingService(messages);
        GeoGeometry paris = GeoGeometry.point(2.3522, 48.8566);
        geocoding.register(new GeocodingService.ScriptedGeocodingChannel("geo_script",
                Map.of(paris.toWkt(), "Paris, France"),
                Map.of("paris, france", paris)));

        eq(geocoding.geocode(root, "Paris, France", "geo_script"), paris);
        eq(geocoding.reverse(root, 2.3522, 48.8566, "geo_script"), "Paris, France");
        isTrue(messages.receipts().stream().anyMatch(r -> r.status() == DeliveryReceipt.Status.SENT));
        isTrue(messages.receipts().stream().anyMatch(r -> r.status() == DeliveryReceipt.Status.RECEIVED));
        size("descriptor exposes no credentials", geocoding.describe(), 1);

        Neutralization.setNeutralized(root, true, "geospatial-bdd");
        try {
            Throwable blocked = throwsOf(Neutralization.NeutralizedException.class,
                    () -> geocoding.geocode(root, "Paris, France", "geo_script"));
            isTrue(String.valueOf(blocked.getMessage()).contains("geocoding"));
            throwsOf(Neutralization.NeutralizedException.class,
                    () -> geocoding.reverse(root, 2.3522, 48.8566, "geo_script"));
        } finally {
            Neutralization.setNeutralized(root, false, "geospatial-bdd");
        }
        eq(geocoding.geocode(root, "Paris, France", "geo_script"), paris);
        throwsOf(IllegalArgumentException.class, () -> geocoding.geocode(root, "Paris, France", "missing"));
    }

    @Test("Given geometry records and a dynamically declared geometry field; when read_group computes a bbox aggregate and the meta model reloads; then the union bounding box is returned and SRID and geometry type remain active")
    public void bboxAggregateAndMetaReload() throws Exception {
        RegistryManager mgr = RegistryPresets.withResModels(Fixtures.tinyModels());
        mgr.addDeclaration(placeModel());
        Store store = new MemoryStore();
        SpatialIndex.reset(store);
        Env root = new Env(mgr.current(), store);
        seedPlaces(root);
        Map<String, Object> row = root.readGroup(PLACE, Query.of(), List.of(),
                List.of("location:bbox")).get(0);
        Object bbox = row.get("location:bbox");
        isTrue("bbox aggregate is a 4-number list", bbox instanceof List<?> l && l.size() == 4);
        List<?> b = (List<?>) bbox;
        numEq(b.get(0), 10); numEq(b.get(1), 10); numEq(b.get(2), 170); numEq(b.get(3), 80);

        new MetaAdmin(mgr, store, EnvRecordOps.factory(mgr, store));
        new MetaModel(mgr, store, EnvRecordOps.factory(mgr, store)).reload();
        FieldDef reloaded = mgr.current().model(PLACE).fields.get("location");
        eq(reloaded.type, FieldType.GEOMETRY);
        numEq(reloaded.srid, 4326);
        eq(reloaded.geometryType, "POINT");
        eq(root.read(PLACE, 1, "location"), "POINT (10 10)");
    }
}
