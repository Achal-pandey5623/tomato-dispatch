package com.tomato.dispatch;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.dispatch.actor.RiderEntity;
import com.tomato.dispatch.actor.RiderRepository;
import com.tomato.dispatch.dispatch.DispatchOfferEntity;
import com.tomato.dispatch.dispatch.DispatchOfferRepository;
import com.tomato.dispatch.dispatch.DispatchQueue;
import com.tomato.dispatch.dispatch.DispatchService;
import com.tomato.dispatch.dispatch.OfferStatus;
import com.tomato.dispatch.location.RiderLocationService;
import com.tomato.dispatch.location.RiderLocationStore;
import com.tomato.dispatch.order.OrderEntity;
import com.tomato.dispatch.order.OrderRepository;
import com.tomato.dispatch.order.OrderStatus;
import com.tomato.dispatch.payment.PaymentSignatureVerifier;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class TomatoDispatchIntegrationTest {

    private static final String WEBHOOK_SECRET = "whsec_aiopen_r2_test";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private RiderRepository riderRepository;

    @Autowired
    private DispatchOfferRepository offerRepository;

    @Autowired
    private RiderLocationService locationService;

    @Autowired
    private RiderLocationStore locationStore;

    @Autowired
    private DispatchService dispatchService;

    private record Actors(List<JsonNode> riders, List<JsonNode> restaurants, List<JsonNode> customers) {}

    private Actors seedActors(int riders, int restaurants, int customers, double lat, double lng, int capacity) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
                "riders", riders,
                "restaurants", restaurants,
                "customers", customers,
                "near", Map.of("lat", lat, "lng", lng),
                "rider_capacity", capacity
        ));
        MvcResult res = mockMvc.perform(post("/api/eval/actors")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.riders.length()").value(riders))
                .andExpect(jsonPath("$.restaurants.length()").value(restaurants))
                .andExpect(jsonPath("$.customers.length()").value(customers))
                .andReturn();

        JsonNode root = objectMapper.readTree(res.getResponse().getContentAsString());
        List<JsonNode> rList = new ArrayList<>();
        root.get("riders").forEach(rList::add);
        List<JsonNode> restList = new ArrayList<>();
        root.get("restaurants").forEach(restList::add);
        List<JsonNode> custList = new ArrayList<>();
        root.get("customers").forEach(custList::add);
        return new Actors(rList, restList, custList);
    }

    private String placeOrder(String customerToken, String restaurantId, String idemKey,
                              double pickupLat, double pickupLng, double dropLat, double dropLng) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
                "restaurant_id", restaurantId,
                "items", List.of(Map.of("name", "Margherita Pizza", "price", 299.00, "quantity", 1)),
                "pickup", Map.of("lat", pickupLat, "lng", pickupLng),
                "dropoff", Map.of("lat", dropLat, "lng", dropLng)
        ));
        MvcResult res = mockMvc.perform(post("/api/orders")
                        .header("Authorization", "Bearer " + customerToken)
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").isNotEmpty())
                .andExpect(jsonPath("$.status").value("PLACED"))
                .andExpect(jsonPath("$.total").value(299.0))
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText();
    }

    private void sendSignedPaymentWebhook(String eventId, String orderId, double amount) throws Exception {
        byte[] raw = objectMapper.writeValueAsBytes(Map.of(
                "id", eventId,
                "type", "payment.succeeded",
                "data", Map.of("order_id", orderId, "amount", amount)
        ));
        String ts = String.valueOf(Instant.now().getEpochSecond());
        String sig = PaymentSignatureVerifier.computeSignature(WEBHOOK_SECRET, ts, raw);
        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", "t=" + ts + ",v1=" + sig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(raw))
                .andExpect(status().isOk());
    }

    @Test
    void endToEndOrderPaymentDispatchTrackingAndSupport() throws Exception {
        Actors actors = seedActors(1, 1, 1, 12.9700, 77.5900, 2);
        String riderId = actors.riders().get(0).get("id").asText();
        String riderToken = actors.riders().get(0).get("token").asText();
        String restId = actors.restaurants().get(0).get("id").asText();
        String restToken = actors.restaurants().get(0).get("token").asText();
        String custToken = actors.customers().get(0).get("token").asText();

        // Missing Idempotency-Key returns consistent error format
        mockMvc.perform(post("/api/orders")
                        .header("Authorization", "Bearer " + custToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("restaurant_id", restId, "total", 100))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("MISSING_IDEMPOTENCY_KEY"));

        // Place order idempotently
        String idemKey = "idem-" + UUID.randomUUID();
        String orderId = placeOrder(custToken, restId, idemKey, 12.9700, 77.5900, 12.9800, 77.6000);

        String duplicateBody = objectMapper.writeValueAsString(Map.of(
                "restaurant_id", restId,
                "items", List.of(Map.of("name", "Margherita Pizza", "price", 299.00, "quantity", 1)),
                "pickup", Map.of("lat", 12.9700, "lng", 77.5900),
                "dropoff", Map.of("lat", 12.9800, "lng", 77.6000)
        ));
        mockMvc.perform(post("/api/orders")
                        .header("Authorization", "Bearer " + custToken)
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(duplicateBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(orderId));

        // Payment gate: cannot ACCEPT before payment succeeds
        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header("Authorization", "Bearer " + restToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"ACCEPTED\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("PAYMENT_REQUIRED"));

        // Bad webhook signature rejected
        byte[] badPayload = objectMapper.writeValueAsBytes(Map.of(
                "id", "evt_bad_" + UUID.randomUUID(),
                "type", "payment.succeeded",
                "data", Map.of("order_id", orderId, "amount", 299.00)
        ));
        String ts = String.valueOf(Instant.now().getEpochSecond());
        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", "t=" + ts + ",v1=deadbeef")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(badPayload))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("INVALID_SIGNATURE"));

        // Valid signed payment webhook succeeds + replay is idempotent
        String payEvt = "evt_pay_" + UUID.randomUUID();
        sendSignedPaymentWebhook(payEvt, orderId, 299.00);
        byte[] replayBytes = objectMapper.writeValueAsBytes(Map.of(
                "id", payEvt,
                "type", "payment.succeeded",
                "data", Map.of("order_id", orderId, "amount", 299.00)
        ));
        String replaySig = PaymentSignatureVerifier.computeSignature(WEBHOOK_SECRET, ts, replayBytes);
        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", "t=" + ts + ",v1=" + replaySig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(replayBytes))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("already_processed"));

        // Illegal transition PLACED -> READY rejected
        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header("Authorization", "Bearer " + restToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"READY\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("INVALID_STATE_TRANSITION"));

        // Legal transitions: PLACED -> ACCEPTED -> READY
        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header("Authorization", "Bearer " + restToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"ACCEPTED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACCEPTED"));

        // Rider pings exact location near restaurant
        mockMvc.perform(post("/api/riders/" + riderId + "/location")
                        .header("Authorization", "Bearer " + riderToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\":12.9701,\"lng\":77.5901}"))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header("Authorization", "Bearer " + restToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"READY\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("READY"));

        // Wait for async dispatch worker to offer the order
        String offerId = waitForOffer(riderId, riderToken, orderId, 5000);
        assertThat(offerId).isNotBlank();

        // Rider accepts offer
        mockMvc.perform(post("/api/riders/" + riderId + "/offers/" + offerId + "/accept")
                        .header("Authorization", "Bearer " + riderToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACCEPTED"))
                .andExpect(jsonPath("$.active_load").value(1));

        // AI Support answers from real DB/tool data
        mockMvc.perform(post("/api/support/ask")
                        .header("Authorization", "Bearer " + custToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "order_id", orderId,
                                "question", "Where is my order?"
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("READY"))
                .andExpect(jsonPath("$.tool_calls.length()").value(5))
                .andExpect(jsonPath("$.answer").value(org.hamcrest.Matchers.containsString("READY")));

        // SSE tracking endpoint connects and returns initial snapshot
        mockMvc.perform(get("/api/orders/" + orderId + "/track")
                        .param("token", custToken))
                .andExpect(status().isOk())
                .andExpect(request().asyncStarted());

        // Rider picks up and delivers (releases capacity)
        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header("Authorization", "Bearer " + riderToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"PICKED_UP\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PICKED_UP"));

        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header("Authorization", "Bearer " + riderToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"DELIVERED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DELIVERED"));

        RiderEntity riderAfter = riderRepository.findById(riderId).orElseThrow();
        assertThat(riderAfter.getActiveLoad()).isZero();
    }

    @Test
    void dispatchRaceNeverAssignsOrderToTwoRiders() throws Exception {
        int racerCount = 12;
        Actors actors = seedActors(racerCount, 1, 1, 12.9500, 77.6500, 2);
        String restId = actors.restaurants().get(0).get("id").asText();
        String restToken = actors.restaurants().get(0).get("token").asText();
        String custToken = actors.customers().get(0).get("token").asText();

        String orderId = placeOrder(custToken, restId, "race-ord-" + UUID.randomUUID(), 12.9500, 77.6500, 12.9600, 77.6600);
        sendSignedPaymentWebhook("evt_race_" + UUID.randomUUID(), orderId, 299.00);
        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header("Authorization", "Bearer " + restToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"ACCEPTED\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header("Authorization", "Bearer " + restToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"READY\"}"))
                .andExpect(status().isOk());

        // Seed 12 competing pending offers for the exact same order to simulate a dispatch race
        Instant now = Instant.now();
        List<DispatchOfferEntity> competing = new ArrayList<>();
        for (int i = 0; i < racerCount; i++) {
            String rid = actors.riders().get(i).get("id").asText();
            DispatchOfferEntity off = new DispatchOfferEntity(
                    "off_race_" + i + "_" + UUID.randomUUID().toString().substring(0, 6),
                    orderId, rid, OfferStatus.PENDING, 0.2 + i * 0.05, 0.2 + i * 0.05, false, now, now.plusSeconds(30)
            );
            competing.add(offerRepository.save(off));
        }

        ExecutorService pool = Executors.newFixedThreadPool(racerCount);
        CountDownLatch ready = new CountDownLatch(racerCount);
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger winners = new AtomicInteger(0);
        AtomicInteger conflicts = new AtomicInteger(0);

        List<Future<Integer>> futures = new ArrayList<>();
        for (int i = 0; i < racerCount; i++) {
            final int idx = i;
            futures.add(pool.submit((Callable<Integer>) () -> {
                String rid = actors.riders().get(idx).get("id").asText();
                String rtok = actors.riders().get(idx).get("token").asText();
                String oid = competing.get(idx).getId();
                ready.countDown();
                go.await();
                int code = mockMvc.perform(post("/api/riders/" + rid + "/offers/" + oid + "/accept")
                                .header("Authorization", "Bearer " + rtok))
                        .andReturn().getResponse().getStatus();
                if (code == 200) winners.incrementAndGet();
                else if (code == 409) conflicts.incrementAndGet();
                return code;
            }));
        }

        assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
        go.countDown();
        for (Future<Integer> f : futures) {
            f.get(10, TimeUnit.SECONDS);
        }
        pool.shutdownNow();

        assertThat(winners.get()).isEqualTo(1);
        assertThat(conflicts.get()).isEqualTo(racerCount - 1);

        OrderEntity persisted = orderRepository.findById(orderId).orElseThrow();
        assertThat(persisted.getAssignedRiderId()).isNotNull();
        assertThat(offerRepository.countByOrderIdAndStatus(orderId, OfferStatus.ACCEPTED)).isEqualTo(1);
    }

    @Test
    void dispatchRaceNeverExceedsRiderCapacity() throws Exception {
        int capacity = 2;
        int orderCount = 6;
        Actors actors = seedActors(1, 1, 1, 12.9200, 77.6200, capacity);
        String riderId = actors.riders().get(0).get("id").asText();
        String riderToken = actors.riders().get(0).get("token").asText();
        String restId = actors.restaurants().get(0).get("id").asText();
        String restToken = actors.restaurants().get(0).get("token").asText();
        String custToken = actors.customers().get(0).get("token").asText();

        List<DispatchOfferEntity> offers = new ArrayList<>();
        Instant now = Instant.now();
        for (int i = 0; i < orderCount; i++) {
            String orderId = placeOrder(custToken, restId, "cap-ord-" + i + "-" + UUID.randomUUID(), 12.9200, 77.6200, 12.9300, 77.6300);
            sendSignedPaymentWebhook("evt_cap_" + i + "_" + UUID.randomUUID(), orderId, 299.00);
            mockMvc.perform(post("/api/orders/" + orderId + "/status")
                            .header("Authorization", "Bearer " + restToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"status\":\"ACCEPTED\"}"))
                    .andExpect(status().isOk());
            mockMvc.perform(post("/api/orders/" + orderId + "/status")
                            .header("Authorization", "Bearer " + restToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"status\":\"READY\"}"))
                    .andExpect(status().isOk());
            offers.add(offerRepository.save(new DispatchOfferEntity(
                    "off_cap_" + i + "_" + UUID.randomUUID().toString().substring(0, 6),
                    orderId, riderId, OfferStatus.PENDING, 0.3, 0.3, false, now, now.plusSeconds(30)
            )));
        }

        ExecutorService pool = Executors.newFixedThreadPool(orderCount);
        CountDownLatch ready = new CountDownLatch(orderCount);
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger accepted = new AtomicInteger(0);
        AtomicInteger rejected = new AtomicInteger(0);

        List<Future<?>> futures = new ArrayList<>();
        for (DispatchOfferEntity off : offers) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                go.await();
                int code = mockMvc.perform(post("/api/riders/" + riderId + "/offers/" + off.getId() + "/accept")
                                .header("Authorization", "Bearer " + riderToken))
                        .andReturn().getResponse().getStatus();
                if (code == 200) accepted.incrementAndGet();
                else if (code == 409) rejected.incrementAndGet();
                return null;
            }));
        }

        assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
        go.countDown();
        for (Future<?> f : futures) {
            f.get(10, TimeUnit.SECONDS);
        }
        pool.shutdownNow();

        assertThat(accepted.get()).isEqualTo(capacity);
        assertThat(rejected.get()).isEqualTo(orderCount - capacity);

        RiderEntity rider = riderRepository.findById(riderId).orElseThrow();
        assertThat(rider.getActiveLoad()).isEqualTo(capacity);
    }

    @Test
    void expiredOfferMovesToNextRiderAndSilentRiderGoesOffline() throws Exception {
        Actors actors = seedActors(2, 1, 1, 12.9000, 77.5000, 1);
        String riderA = actors.riders().get(0).get("id").asText();
        String riderAToken = actors.riders().get(0).get("token").asText();
        String riderB = actors.riders().get(1).get("id").asText();
        String riderBToken = actors.riders().get(1).get("token").asText();
        String restId = actors.restaurants().get(0).get("id").asText();
        String restToken = actors.restaurants().get(0).get("token").asText();
        String custToken = actors.customers().get(0).get("token").asText();

        // Position A very close, B slightly farther
        locationService.ingestLocation(riderA, 12.9001, 77.5001, Instant.now());
        locationService.ingestLocation(riderB, 12.9050, 77.5050, Instant.now());

        String orderId = placeOrder(custToken, restId, "exp-ord-" + UUID.randomUUID(), 12.9000, 77.5000, 12.9100, 77.5100);
        sendSignedPaymentWebhook("evt_exp_" + UUID.randomUUID(), orderId, 299.00);
        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header("Authorization", "Bearer " + restToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"ACCEPTED\"}"))
                .andExpect(status().isOk());

        // Create an already-expired offer for riderA directly, ensure expiry sweep hands off to riderB
        OrderEntity order = orderRepository.findById(orderId).orElseThrow();
        order.setStatus(OrderStatus.READY);
        order.setReadyAt(Instant.now());
        orderRepository.save(order);

        offerRepository.save(new DispatchOfferEntity(
                "off_exp_" + UUID.randomUUID().toString().substring(0, 8),
                orderId, riderA, OfferStatus.PENDING, 0.05, 0.05, false,
                Instant.now().minusSeconds(40), Instant.now().minusSeconds(5)
        ));

        int expiredCount = dispatchService.expireTimedOutOffers();
        assertThat(expiredCount).isGreaterThanOrEqualTo(1);

        String secondOffer = waitForOffer(riderB, riderBToken, orderId, 5000);
        assertThat(secondOffer).isNotBlank();

        // Verify silent rider (> 60s) goes offline on sweep
        RiderEntity staleRider = riderRepository.findById(riderA).orElseThrow();
        staleRider.setLastSeenAt(Instant.now().minusSeconds(120));
        riderRepository.save(staleRider);
        locationStore.upsert(riderA, 12.9001, 77.5001, Instant.now().minusSeconds(120));

        int markedOffline = locationService.sweepOfflineRiders();
        assertThat(markedOffline).isGreaterThanOrEqualTo(1);
        assertThat(riderRepository.findById(riderA).orElseThrow().isOnline()).isFalse();
    }

    private String waitForOffer(String riderId, String riderToken, String orderId, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            MvcResult res = mockMvc.perform(get("/api/riders/" + riderId + "/offers")
                            .header("Authorization", "Bearer " + riderToken))
                    .andExpect(status().isOk())
                    .andReturn();
            JsonNode offers = objectMapper.readTree(res.getResponse().getContentAsString()).get("offers");
            for (JsonNode off : offers) {
                if (orderId.equals(off.get("order_id").asText())) {
                    return off.get("offer_id").asText();
                }
            }
            Thread.sleep(100);
        }
        return null;
    }
}
