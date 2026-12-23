package com.inventrypro.hospital;

/** Distance on the ground between two GPS points. */
final class Geo {
    private static final double EARTH_M = 6_371_008.8;

    private Geo() {}

    /** Metres between two points (haversine). */
    static double metres(double lat1, double lon1, double lat2, double lon2) {
        double dLat = Math.toRadians(lat2 - lat1), dLon = Math.toRadians(lon2 - lon1);
        double a = Math.pow(Math.sin(dLat / 2), 2) + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) * Math.pow(Math.sin(dLon / 2), 2);
        return 2 * EARTH_M * Math.asin(Math.min(1, Math.sqrt(a)));
    }
}
