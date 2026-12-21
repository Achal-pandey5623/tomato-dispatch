package com.tomato.dispatch.common;

public final class GeoUtils {

    private static final double EARTH_RADIUS_KM = 6371.0088;
    private static final double ROAD_FACTOR = 1.25;

    private GeoUtils() {}

    public static double haversineKm(double lat1, double lng1, double lat2, double lng2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLng = Math.toRadians(lng2 - lng1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLng / 2) * Math.sin(dLng / 2);
        double c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
        return EARTH_RADIUS_KM * c;
    }

    public static int estimateEtaSeconds(double distanceKm, double avgSpeedKmh) {
        double effectiveSpeed = avgSpeedKmh > 0 ? avgSpeedKmh : 25.0;
        double roadDistanceKm = Math.max(0.0, distanceKm) * ROAD_FACTOR;
        int seconds = (int) Math.round((roadDistanceKm / effectiveSpeed) * 3600.0);
        return Math.max(seconds, distanceKm > 0.02 ? 30 : 0);
    }

    public static String geohashCell(double lat, double lng, double cellDegrees) {
        long latBucket = (long) Math.floor(lat / cellDegrees);
        long lngBucket = (long) Math.floor(lng / cellDegrees);
        return latBucket + ":" + lngBucket;
    }
}
