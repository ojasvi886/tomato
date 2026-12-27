#!/usr/bin/env python3
"""Seed and exercise paid orders with moving riders against local Tomato Live."""

import hashlib
import hmac
import json
import os
import sys
import time
import urllib.error
import urllib.request
import uuid
import threading
from concurrent.futures import ThreadPoolExecutor, as_completed

BASE = os.environ.get("TOMATO_URL", "http://127.0.0.1:8080").rstrip("/")
SECRET = os.environ.get("WEBHOOK_SECRET")
LAT, LNG = 12.9716, 77.5946
ORDER_COUNT = int(os.environ.get("SIM_ORDERS", "200"))
RIDER_COUNT = int(os.environ.get("SIM_RIDERS", "100"))
SIM_CONCURRENCY = max(1, int(os.environ.get("SIM_CONCURRENCY", "30")))


def request(method, path, body=None, token=None, headers=None):
    data = None if body is None else json.dumps(body, separators=(",", ":")).encode()
    for attempt in range(6):
        req = urllib.request.Request(BASE + path, data=data, method=method)
        req.add_header("Content-Type", "application/json")
        if token:
            req.add_header("Authorization", "Bearer " + token)
        for key, value in (headers or {}).items():
            req.add_header(key, value)
        try:
            with urllib.request.urlopen(req, timeout=30) as response:
                return json.loads(response.read()) if response.status != 204 else {}
        except urllib.error.HTTPError as error:
            if error.code == 429:
                retry_after = float(error.headers.get("Retry-After", "1"))
                time.sleep(max(0.1, retry_after))
                continue
            raise RuntimeError(f"{method} {path}: HTTP {error.code}: {error.read().decode()}") from error
        except urllib.error.URLError:
            if attempt == 5:
                raise
            time.sleep(min(8, 0.5 * (2 ** attempt)))
    raise RuntimeError(f"{method} {path}: retry limit exceeded")


def signed_payment(order_id, amount):
    event = {"id": str(uuid.uuid4()), "type": "payment.succeeded",
             "data": {"order_id": order_id, "amount": amount}}
    raw = json.dumps(event, separators=(",", ":"))
    timestamp = str(int(time.time()))
    digest = hmac.new(SECRET.encode(), (timestamp + "." + raw).encode(), hashlib.sha256).hexdigest()
    return request("POST", "/api/payments/webhook", event,
                   headers={"X-Signature": f"t={timestamp},v1={digest}"})


def main():
    run_started = time.monotonic()
    if not SECRET:
        sys.exit("Set WEBHOOK_SECRET to the same local value used by the API")
    if ORDER_COUNT < 1 or RIDER_COUNT < 1:
        sys.exit("SIM_ORDERS and SIM_RIDERS must both be positive")
    actors = request("POST", "/api/eval/actors", {
        "riders": RIDER_COUNT, "restaurants": 1, "customers": ORDER_COUNT,
        "near": {"lat": LAT, "lng": LNG}, "rider_capacity": 2,
    })
    riders, restaurant, customers = actors["riders"], actors["restaurants"][0], actors["customers"]
    for rider in riders:
        request("POST", f"/api/riders/{rider['id']}/location", {"lat": LAT, "lng": LNG}, rider["token"])
    print(f"Seeded {RIDER_COUNT} riders and sent initial pings", flush=True)

    stop_heartbeats = threading.Event()

    def keep_riders_online():
        with ThreadPoolExecutor(max_workers=25) as pool:
            while not stop_heartbeats.wait(25):
                jobs = [pool.submit(request, "POST", f"/api/riders/{rider['id']}/location",
                                    {"lat": LAT, "lng": LNG}, rider["token"]) for rider in riders]
                for job in jobs:
                    try:
                        job.result()
                    except Exception as error:
                        if "HTTP 429" not in str(error):
                            print(f"Rider keepalive failed: {error}", file=sys.stderr, flush=True)

    heartbeat = threading.Thread(target=keep_riders_online, daemon=True)
    heartbeat.start()

    prepare_started = time.monotonic()

    def prepare_order(index_customer):
        index, customer = index_customer
        amount = 1000 + index
        created = request("POST", "/api/orders", {
            "restaurant_id": restaurant["id"], "total": amount,
            "delivery_lat": LAT + (index % 20) * 0.0005,
            "delivery_lng": LNG + (index % 15) * 0.0005,
        }, customer["token"], {"Idempotency-Key": str(uuid.uuid4())})
        signed_payment(created["id"], amount)
        request("POST", f"/api/orders/{created['id']}/status", {"status": "READY"}, restaurant["token"])
        return index, created["id"]

    orders_by_index = {}
    with ThreadPoolExecutor(max_workers=min(SIM_CONCURRENCY, ORDER_COUNT)) as pool:
        futures = [pool.submit(prepare_order, pair) for pair in enumerate(customers)]
        for future in as_completed(futures):
            index, order_id = future.result()
            orders_by_index[index] = order_id
            completed = len(orders_by_index)
            if completed % 25 == 0 or completed == ORDER_COUNT:
                print(f"Prepared {completed}/{ORDER_COUNT} paid ready orders", flush=True)
    orders = [orders_by_index[index] for index in range(ORDER_COUNT)]
    prepared_at = time.monotonic()
    print(f"Order preparation seconds: {prepared_at - prepare_started:.2f}", flush=True)

    print(f"Rider heartbeat continues for all {RIDER_COUNT} riders during dispatch", flush=True)

    target_orders = set(orders)
    dispatch_started = time.monotonic()
    delivered, assigned, active_load, violations = set(), set(), {}, 0
    deadline = time.monotonic() + 300
    while len(delivered) < len(orders) and time.monotonic() < deadline:
        def get_offers(rider):
            offers = request("GET", f"/api/riders/{rider['id']}/offers", token=rider["token"])["offers"]
            return rider, offers

        with ThreadPoolExecutor(max_workers=min(SIM_CONCURRENCY, RIDER_COUNT)) as pool:
            rider_offers = list(pool.map(get_offers, riders))

        def process_rider(row):
            rider, offers = row
            rider_assigned, rider_delivered, rider_violations = [], [], 0
            for offer in offers:
                try:
                    request("POST", f"/api/riders/{rider['id']}/offers/{offer['offer_id']}/accept", {}, rider["token"])
                except RuntimeError as error:
                    # Offers expire after 30 seconds. An offer can expire between
                    # polling and acceptance while the simulator is under load.
                    if "HTTP 409" in str(error):
                        continue
                    raise
                batch = [offer["order_id"]]
                if offer.get("second_order_id"):
                    batch.append(offer["second_order_id"])
                if len(batch) > rider["capacity"]:
                    rider_violations += 1
                for order_id in batch:
                    if order_id in target_orders:
                        rider_assigned.append(order_id)
                    request("POST", f"/api/orders/{order_id}/status", {"status": "PICKED_UP"}, rider["token"])
                    request("POST", f"/api/orders/{order_id}/status", {"status": "DELIVERED"}, rider["token"])
                    if order_id in target_orders:
                        rider_delivered.append(order_id)
            return rider_assigned, rider_delivered, rider_violations

        with ThreadPoolExecutor(max_workers=min(SIM_CONCURRENCY, RIDER_COUNT)) as pool:
            results = list(pool.map(process_rider, rider_offers))
        for rider_assigned, rider_delivered, rider_violations in results:
            violations += rider_violations
            for order_id in rider_assigned:
                if order_id in assigned:
                    violations += 1
                assigned.add(order_id)
            delivered.update(rider_delivered)
        time.sleep(0.25)

    finished_at = time.monotonic()
    print(json.dumps({"orders_created": len(orders), "orders_assigned": len(assigned),
                      "orders_delivered": len(delivered), "capacity_or_duplicate_violations": violations,
                      "timed_out": len(delivered) != len(target_orders),
                      "elapsed_seconds": round(finished_at - run_started, 2),
                      "dispatch_and_delivery_seconds": round(finished_at - dispatch_started, 2)}, indent=2))
    if len(delivered) != len(target_orders) or violations:
        stop_heartbeats.set()
        sys.exit(1)
    stop_heartbeats.set()


if __name__ == "__main__":
    main()
