package jodoo.core.geo;

import jodoo.core.integration.Neutralization;
import jodoo.core.message.DeliveryReceipt;
import jodoo.core.message.MessageChannel;
import jodoo.core.message.MessageEnvelope;
import jodoo.core.message.MessageService;
import jodoo.core.orm.Env;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * R36 address geocoding and reverse geocoding routed through the R33 message
 * channel abstraction. No provider is registered by default: geocoding is
 * opt-in and every request is blocked by R34 neutralization.
 */
public final class GeocodingService {
    public interface GeocodingChannel extends MessageChannel {
        GeoGeometry geocode(Env env, String address) throws Exception;

        String reverse(Env env, double longitude, double latitude) throws Exception;
    }

    private static final int MAX_ADDRESS = 512;

    private final MessageService messages;
    private final Map<String, GeocodingChannel> channels = new LinkedHashMap<>();

    public GeocodingService(MessageService messages) {
        if (messages == null) throw new IllegalArgumentException("message service is required");
        this.messages = messages;
    }

    public synchronized void register(GeocodingChannel channel) {
        if (channel == null) throw new IllegalArgumentException("geocoding channel is required");
        messages.register(channel);
        channels.put(channel.id(), channel);
    }

    public synchronized void unregister(String id) {
        channels.remove(id);
        messages.unregister(id);
    }

    public synchronized List<Map<String, Object>> describe() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (String id : channels.keySet()) {
            Map<String, Object> d = new LinkedHashMap<>(channels.get(id).describe());
            d.put("kind", "geocoding");
            out.add(Map.copyOf(d));
        }
        return List.copyOf(out);
    }

    private GeocodingChannel require(String channelId) {
        if (channelId == null || channelId.isBlank())
            throw new IllegalArgumentException("geocoding channel is required");
        GeocodingChannel channel = channels.get(channelId);
        if (channel == null) throw new IllegalArgumentException("geocoding is disabled (no channel: " + channelId + ")");
        return channel;
    }

    public GeoGeometry geocode(Env env, String address, String channelId) throws Exception {
        Neutralization.assertEgressAllowed(env, "geocoding");
        if (address == null || address.isBlank() || address.length() > MAX_ADDRESS)
            throw new IllegalArgumentException("invalid geocoding address");
        GeocodingChannel channel = require(channelId);
        String key = "geo:" + UUID.randomUUID();
        MessageEnvelope out = MessageEnvelope.outbound("geo-q-" + UUID.randomUUID(), channelId,
                List.of(channelId), "geocode", address, key);
        messages.send(env, out, List.of(channelId));
        Neutralization.assertEgressAllowed(env, "geocoding");
        GeoGeometry result = channel.geocode(env, address);
        if (result == null || result.srid() != GeoGeometry.DEFAULT_SRID)
            throw new IllegalArgumentException("geocoder must return a WGS84 geometry");
        MessageEnvelope response = MessageEnvelope.inbound("geo-r-" + UUID.randomUUID(), channelId,
                channelId, "geocode.result", result.toWkt(true), "geo-resp:" + UUID.randomUUID());
        messages.ingest(env, response);
        return result;
    }

    public String reverse(Env env, double longitude, double latitude, String channelId) throws Exception {
        Neutralization.assertEgressAllowed(env, "reverse_geocoding");
        if (!Double.isFinite(longitude) || longitude < -180 || longitude > 180
                || !Double.isFinite(latitude) || latitude < -90 || latitude > 90)
            throw new IllegalArgumentException("invalid reverse geocoding coordinates");
        GeocodingChannel channel = require(channelId);
        String key = "rev:" + UUID.randomUUID();
        String coords = longitude + "," + latitude;
        MessageEnvelope out = MessageEnvelope.outbound("geo-rq-" + UUID.randomUUID(), channelId,
                List.of(channelId), "reverse_geocode", coords, key);
        messages.send(env, out, List.of(channelId));
        Neutralization.assertEgressAllowed(env, "reverse_geocoding");
        String address = channel.reverse(env, longitude, latitude);
        if (address == null || address.isBlank() || address.length() > MAX_ADDRESS)
            throw new IllegalArgumentException("invalid reverse geocoding result");
        MessageEnvelope response = MessageEnvelope.inbound("geo-rr-" + UUID.randomUUID(), channelId,
                channelId, "reverse_geocode.result", address, "rev-resp:" + UUID.randomUUID());
        messages.ingest(env, response);
        return address;
    }

    /** In-memory scripted channel for offline tests and local demos; never opens a socket. */
    public static final class ScriptedGeocodingChannel implements GeocodingChannel {
        private final Map<String, String> addresses;
        private final Map<String, GeoGeometry> points;

        public ScriptedGeocodingChannel(String id, Map<String, String> addresses,
                                        Map<String, GeoGeometry> points) {
            this.id = id;
            this.addresses = Map.copyOf(addresses);
            this.points = Map.copyOf(points);
        }

        private final String id;

        @Override public String id() { return id; }
        @Override public String kind() { return "geocoding"; }

        @Override public DeliveryReceipt send(Env env, MessageEnvelope envelope) {
            Neutralization.assertEgressAllowed(env, "geocoding");
            return new DeliveryReceipt(envelope.id(), id(), DeliveryReceipt.Status.SENT,
                    "scripted", envelope.idempotencyKey(), null);
        }

        @Override public GeoGeometry geocode(Env env, String address) {
            Neutralization.assertEgressAllowed(env, "geocoding");
            String key = address.trim().toLowerCase(Locale.ROOT);
            GeoGeometry g = points.get(key);
            if (g == null) throw new IllegalArgumentException("unknown address: " + address);
            return g;
        }

        @Override public String reverse(Env env, double longitude, double latitude) {
            Neutralization.assertEgressAllowed(env, "reverse_geocoding");
            String key = GeoGeometry.point(longitude, latitude).toWkt();
            String address = addresses.get(key);
            if (address == null) throw new IllegalArgumentException("unknown coordinates: " + key);
            return address;
        }
    }
}
