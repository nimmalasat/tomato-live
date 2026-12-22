package com.tomato.live.tracking;

/** Straight-line estimate. Every constant is an assumption; there is no traffic data. */
public final class EtaCalculator {

    private static final double ROAD_FACTOR = 1.3;
    private static final double SPEED_KMH = 20;
    private static final long HANDOVER_SECONDS = 180;
    private static final long ASSUMED_PICKUP_SECONDS = 480;

    public record Position(double lat, double lng) {
    }

    /** rider is null when no rider is assigned or the position is unknown. */
    public static Long etaSeconds(String status, long readyInSeconds, Position rider,
            Position restaurant, Position drop) {
        long delivery = travelSeconds(restaurant, drop);
        return switch (status) {
            case "PICKED_UP" -> rider == null ? delivery : travelSeconds(rider, drop);
            case "PLACED", "ACCEPTED", "READY" -> rider == null
                    ? readyInSeconds + ASSUMED_PICKUP_SECONDS + delivery
                    : Math.max(readyInSeconds, travelSeconds(rider, restaurant)) + HANDOVER_SECONDS + delivery;
            default -> null;
        };
    }

    static long travelSeconds(Position from, Position to) {
        double dLat = Math.toRadians(to.lat() - from.lat());
        double dLng = Math.toRadians(to.lng() - from.lng());
        double a = Math.pow(Math.sin(dLat / 2), 2) + Math.cos(Math.toRadians(from.lat()))
                * Math.cos(Math.toRadians(to.lat())) * Math.pow(Math.sin(dLng / 2), 2);
        double km = 2 * 6371 * Math.asin(Math.sqrt(a));
        return Math.round(km * ROAD_FACTOR / SPEED_KMH * 3600);
    }

    private EtaCalculator() {
    }
}
