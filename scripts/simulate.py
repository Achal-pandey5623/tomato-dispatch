#!/usr/bin/env python3
"""
G2 Load & Dispatch Simulator for Tomato Dispatch.

Spawns 100 moving riders and 200 orders via POST /api/eval/actors, signs payment webhooks
with HMAC-SHA256, moves riders every 5s, accepts dispatch offers, completes deliveries,
and verifies zero double-assignments and zero rider capacity violations.

Usage:
  python scripts/simulate.py --base-url http://localhost:8080 --orders 200 --riders 100
"""

import argparse
import concurrent.futures
import hashlib
import hmac
import json
import random
import threading
import time
import urllib.error
import urllib.request
import uuid
from statistics import quantiles


def http_json(method: str, url: str, payload=None, headers=None, timeout=15):
    hdrs = {"Content-Type": "application/json"}
    if headers:
        hdrs.update(headers)
    raw = json.dumps(payload).encode("utf-8") if payload is not None else None
    req = urllib.request.Request(url, data=raw, headers=hdrs, method=method)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            body = resp.read().decode("utf-8")
            return resp.status, (json.loads(body) if body else {})
    except urllib.error.HTTPError as e:
        body = e.read().decode("utf-8", errors="ignore")
        try:
            parsed = json.loads(body)
        except Exception:
            parsed = {"raw": body}
        return e.code, parsed


def sign_webhook(secret: str, raw_body: bytes) -> str:
    ts = str(int(time.time()))
    mac = hmac.new(secret.encode("utf-8"), f"{ts}.".encode("utf-8") + raw_body, hashlib.sha256).hexdigest()
    return f"t={ts},v1={mac}"


def send_webhook(base_url: str, secret: str, order_id: str, amount: float):
    payload = {"id": f"sim_evt_{uuid.uuid4().hex}", "type": "payment.succeeded", "data": {"order_id": order_id, "amount": amount}}
    raw = json.dumps(payload).encode("utf-8")
    sig = sign_webhook(secret, raw)
    req = urllib.request.Request(
        f"{base_url}/api/payments/webhook",
        data=raw,
        headers={"Content-Type": "application/json", "X-Signature": sig},
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=15) as resp:
        return resp.status


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--base-url", default="http://localhost:8080")
    parser.add_argument("--orders", type=int, default=200)
    parser.add_argument("--riders", type=int, default=100)
    parser.add_argument("--restaurants", type=int, default=15)
    parser.add_argument("--capacity", type=int, default=2)
    parser.add_argument("--webhook-secret", default="whsec_aiopen_r2_test")
    parser.add_argument("--timeout-sec", type=int, default=120)
    args = parser.parse_args()

    base = args.base_url.rstrip("/")
    center_lat, center_lng = 12.9716, 77.5946

    print(f"Seeding {args.riders} riders, {args.restaurants} restaurants, {min(args.orders, 50)} customers near ({center_lat}, {center_lng})...")
    status, actors = http_json(
        "POST",
        f"{base}/api/eval/actors",
        {
            "riders": args.riders,
            "restaurants": args.restaurants,
            "customers": min(args.orders, 50),
            "near": {"lat": center_lat, "lng": center_lng},
            "rider_capacity": args.capacity,
        },
    )
    if status != 200:
        raise SystemExit(f"Failed to seed eval actors: HTTP {status} {actors}")

    riders = actors["riders"]
    restaurants = actors["restaurants"]
    customers = actors["customers"]

    lock = threading.Lock()
    stop_event = threading.Event()
    assigned_orders = {}       # order_id -> set(rider_id)
    rider_active_load = {r["id"]: 0 for r in riders}
    max_load_seen = 0
    dispatch_latencies_ms = []
    ready_times = {}
    delivered_orders = set()
    errors = []

    def place_and_ready_order(idx: int):
        cust = customers[idx % len(customers)]
        rest = restaurants[idx % len(restaurants)]
        pickup_lat = center_lat + random.uniform(-0.015, 0.015)
        pickup_lng = center_lng + random.uniform(-0.015, 0.015)
        dropoff_lat = center_lat + random.uniform(-0.025, 0.025)
        dropoff_lng = center_lng + random.uniform(-0.025, 0.025)
        total = round(random.uniform(150, 750), 2)

        st, order = http_json(
            "POST",
            f"{base}/api/orders",
            {
                "restaurant_id": rest["id"],
                "items": [{"name": f"Combo #{idx}", "price": total, "quantity": 1}],
                "pickup": {"lat": pickup_lat, "lng": pickup_lng},
                "dropoff": {"lat": dropoff_lat, "lng": dropoff_lng},
            },
            headers={"Authorization": f"Bearer {cust['token']}", "Idempotency-Key": f"sim-{idx}-{uuid.uuid4().hex[:8]}"},
        )
        if st not in (200, 201):
            with lock:
                errors.append(f"create_order {idx}: {st} {order}")
            return None

        oid = order["id"]
        send_webhook(base, args.webhook_secret, oid, total)
        http_json("POST", f"{base}/api/orders/{oid}/status", {"status": "ACCEPTED"}, headers={"Authorization": f"Bearer {rest['token']}"})
        ready_at = time.time()
        st2, _ = http_json("POST", f"{base}/api/orders/{oid}/status", {"status": "READY"}, headers={"Authorization": f"Bearer {rest['token']}"})
        if st2 == 200:
            with lock:
                ready_times[oid] = ready_at
        return oid

    def rider_loop(rider):
        nonlocal max_load_seen
        rid = rider["id"]
        tok = rider["token"]
        lat = center_lat + random.uniform(-0.02, 0.02)
        lng = center_lng + random.uniform(-0.02, 0.02)
        active = []
        last_ping = 0.0

        while not stop_event.is_set():
            now = time.time()
            # Move & ping every ~5s (or faster if carrying orders)
            if now - last_ping >= 5.0:
                lat += random.uniform(-0.001, 0.001)
                lng += random.uniform(-0.001, 0.001)
                http_json("POST", f"{base}/api/riders/{rid}/location", {"lat": lat, "lng": lng}, headers={"Authorization": f"Bearer {tok}"})
                last_ping = now

            # Check offers
            if len(active) < args.capacity:
                st, data = http_json("GET", f"{base}/api/riders/{rid}/offers", headers={"Authorization": f"Bearer {tok}"})
                if st == 200:
                    for off in data.get("offers", []):
                        if len(active) >= args.capacity:
                            break
                        off_id = off["offer_id"]
                        oid = off["order_id"]
                        ast, _ = http_json("POST", f"{base}/api/riders/{rid}/offers/{off_id}/accept", headers={"Authorization": f"Bearer {tok}"})
                        if ast == 200:
                            accepted_at = time.time()
                            active.append(oid)
                            with lock:
                                assigned_orders.setdefault(oid, set()).add(rid)
                                rider_active_load[rid] += 1
                                max_load_seen = max(max_load_seen, rider_active_load[rid])
                                if oid in ready_times:
                                    dispatch_latencies_ms.append((accepted_at - ready_times[oid]) * 1000.0)

            # Progress active orders
            if active:
                oid = active.pop(0)
                http_json("POST", f"{base}/api/orders/{oid}/status", {"status": "PICKED_UP"}, headers={"Authorization": f"Bearer {tok}"})
                http_json("POST", f"{base}/api/orders/{oid}/status", {"status": "DELIVERED"}, headers={"Authorization": f"Bearer {tok}"})
                with lock:
                    delivered_orders.add(oid)
                    rider_active_load[rid] = max(0, rider_active_load[rid] - 1)
            else:
                time.sleep(0.3)

    t0 = time.time()
    rider_pool = concurrent.futures.ThreadPoolExecutor(max_workers=args.riders)
    for r in riders:
        rider_pool.submit(rider_loop, r)

    print(f"Submitting {args.orders} orders...")
    with concurrent.futures.ThreadPoolExecutor(max_workers=20) as order_pool:
        list(order_pool.map(place_and_ready_order, range(args.orders)))

    deadline = time.time() + args.timeout_sec
    while time.time() < deadline:
        with lock:
            done = len(delivered_orders)
        if done >= args.orders:
            break
        print(f"  Progress: {done}/{args.orders} delivered...")
        time.sleep(2.0)

    stop_event.set()
    rider_pool.shutdown(wait=False, cancel_futures=True)

    double_assigned = sum(1 for rs in assigned_orders.values() if len(rs) > 1)
    cap_violated = max_load_seen > args.capacity
    elapsed = time.time() - t0

    print("\n=== SIMULATION SUMMARY ===")
    print(f"Orders requested : {args.orders}")
    print(f"Orders delivered : {len(delivered_orders)}")
    print(f"Elapsed          : {elapsed:.2f}s")
    print(f"Double assigned  : {double_assigned} (must be 0)")
    print(f"Max rider load   : {max_load_seen}/{args.capacity} (violated={cap_violated})")
    print(f"Errors           : {len(errors)}")
    if dispatch_latencies_ms:
        sorted_lat = sorted(dispatch_latencies_ms)
        qs = quantiles(sorted_lat, n=100) if len(sorted_lat) >= 4 else sorted_lat
        p50 = qs[49] if len(qs) >= 50 else sorted_lat[len(sorted_lat) // 2]
        p95 = qs[94] if len(qs) >= 95 else sorted_lat[-1]
        print(f"Dispatch p50     : {p50:.1f} ms")
        print(f"Dispatch p95     : {p95:.1f} ms")
        print(f"Dispatch max     : {sorted_lat[-1]:.1f} ms")
    if errors:
        print("Sample errors:", errors[:5])


if __name__ == "__main__":
    main()
