package com.tomato.dispatch.location;

import java.time.Instant;

public interface LocationUpdateListener {
    void onRiderLocationUpdated(String riderId, double lat, double lng, Instant timestamp);
}
