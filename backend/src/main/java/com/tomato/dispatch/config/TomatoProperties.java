package com.tomato.dispatch.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

@ConfigurationProperties(prefix = "tomato")
public class TomatoProperties {

    private Jwt jwt = new Jwt();
    private Eval eval = new Eval();
    private Payments payments = new Payments();
    private Rider rider = new Rider();
    private Dispatch dispatch = new Dispatch();
    private Ai ai = new Ai();
    private RateLimit rateLimit = new RateLimit();
    private Sse sse = new Sse();

    public Jwt getJwt() { return jwt; }
    public void setJwt(Jwt jwt) { this.jwt = jwt; }
    public Eval getEval() { return eval; }
    public void setEval(Eval eval) { this.eval = eval; }
    public Payments getPayments() { return payments; }
    public void setPayments(Payments payments) { this.payments = payments; }
    public Rider getRider() { return rider; }
    public void setRider(Rider rider) { this.rider = rider; }
    public Dispatch getDispatch() { return dispatch; }
    public void setDispatch(Dispatch dispatch) { this.dispatch = dispatch; }
    public Ai getAi() { return ai; }
    public void setAi(Ai ai) { this.ai = ai; }
    public RateLimit getRateLimit() { return rateLimit; }
    public void setRateLimit(RateLimit rateLimit) { this.rateLimit = rateLimit; }
    public Sse getSse() { return sse; }
    public void setSse(Sse sse) { this.sse = sse; }

    public static class Jwt {
        private String secret = "";
        private long expirationSeconds = 86400;

        public String getSecret() { return secret; }
        public void setSecret(String secret) { this.secret = secret; }
        public long getExpirationSeconds() { return expirationSeconds; }
        public void setExpirationSeconds(long expirationSeconds) { this.expirationSeconds = expirationSeconds; }
    }

    public static class Eval {
        private boolean hooksEnabled = true;

        public boolean isHooksEnabled() { return hooksEnabled; }
        public void setHooksEnabled(boolean hooksEnabled) { this.hooksEnabled = hooksEnabled; }
    }

    public static class Payments {
        private String webhookSecret = "";
        private long webhookToleranceSeconds = 300;

        public String getWebhookSecret() { return webhookSecret; }
        public void setWebhookSecret(String webhookSecret) { this.webhookSecret = webhookSecret; }
        public long getWebhookToleranceSeconds() { return webhookToleranceSeconds; }
        public void setWebhookToleranceSeconds(long webhookToleranceSeconds) { this.webhookToleranceSeconds = webhookToleranceSeconds; }
    }

    public static class Rider {
        private long offlineAfterSeconds = 60;
        private long offlineSweepMs = 5000;
        private double avgSpeedKmh = 25.0;

        public long getOfflineAfterSeconds() { return offlineAfterSeconds; }
        public void setOfflineAfterSeconds(long offlineAfterSeconds) { this.offlineAfterSeconds = offlineAfterSeconds; }
        public long getOfflineSweepMs() { return offlineSweepMs; }
        public void setOfflineSweepMs(long offlineSweepMs) { this.offlineSweepMs = offlineSweepMs; }
        public double getAvgSpeedKmh() { return avgSpeedKmh; }
        public void setAvgSpeedKmh(double avgSpeedKmh) { this.avgSpeedKmh = avgSpeedKmh; }
    }

    public static class Dispatch {
        private long offerTimeoutSeconds = 30;
        private long expirySweepMs = 1000;
        private int workerThreads = 4;
        private List<Double> searchRadiiKm = List.of(3.0, 6.0, 12.0, 25.0, 100.0);
        private double batchMaxDetourKm = 2.5;
        private boolean redisEnabled = false;

        public long getOfferTimeoutSeconds() { return offerTimeoutSeconds; }
        public void setOfferTimeoutSeconds(long offerTimeoutSeconds) { this.offerTimeoutSeconds = offerTimeoutSeconds; }
        public long getExpirySweepMs() { return expirySweepMs; }
        public void setExpirySweepMs(long expirySweepMs) { this.expirySweepMs = expirySweepMs; }
        public int getWorkerThreads() { return workerThreads; }
        public void setWorkerThreads(int workerThreads) { this.workerThreads = workerThreads; }
        public List<Double> getSearchRadiiKm() { return searchRadiiKm; }
        public void setSearchRadiiKm(List<Double> searchRadiiKm) { this.searchRadiiKm = searchRadiiKm; }
        public double getBatchMaxDetourKm() { return batchMaxDetourKm; }
        public void setBatchMaxDetourKm(double batchMaxDetourKm) { this.batchMaxDetourKm = batchMaxDetourKm; }
        public boolean isRedisEnabled() { return redisEnabled; }
        public void setRedisEnabled(boolean redisEnabled) { this.redisEnabled = redisEnabled; }
    }

    public static class Ai {
        private String apiKey = "";
        private String apiUrl = "https://api.openai.com/v1/chat/completions";
        private String model = "gpt-4o-mini";

        public String getApiKey() { return apiKey; }
        public void setApiKey(String apiKey) { this.apiKey = apiKey; }
        public String getApiUrl() { return apiUrl; }
        public void setApiUrl(String apiUrl) { this.apiUrl = apiUrl; }
        public String getModel() { return model; }
        public void setModel(String model) { this.model = model; }
    }

    public static class RateLimit {
        private boolean enabled = true;
        private int defaultRequestsPerMinute = 600;
        private int locationRequestsPerMinute = 1200;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public int getDefaultRequestsPerMinute() { return defaultRequestsPerMinute; }
        public void setDefaultRequestsPerMinute(int defaultRequestsPerMinute) { this.defaultRequestsPerMinute = defaultRequestsPerMinute; }
        public int getLocationRequestsPerMinute() { return locationRequestsPerMinute; }
        public void setLocationRequestsPerMinute(int locationRequestsPerMinute) { this.locationRequestsPerMinute = locationRequestsPerMinute; }
    }

    public static class Sse {
        private long timeoutMs = 1800000;
        private long heartbeatMs = 15000;

        public long getTimeoutMs() { return timeoutMs; }
        public void setTimeoutMs(long timeoutMs) { this.timeoutMs = timeoutMs; }
        public long getHeartbeatMs() { return heartbeatMs; }
        public void setHeartbeatMs(long heartbeatMs) { this.heartbeatMs = heartbeatMs; }
    }
}
