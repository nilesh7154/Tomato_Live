"""Run only against an isolated evaluation environment. Uses the Python standard library."""
import argparse
import json
import math
import os
import time
import uuid
from concurrent.futures import ThreadPoolExecutor
from urllib.request import Request, urlopen
from mock_payment_webhook import sign_payload

parser = argparse.ArgumentParser()
parser.add_argument("--url", default="http://localhost:8081")
parser.add_argument("--orders", type=int, default=200)
parser.add_argument("--riders", type=int, default=100)
parser.add_argument("--seconds", type=int, default=300)
args = parser.parse_args()
secret = os.environ["PAYMENT_WEBHOOK_SECRET"]
latencies = []
near = dict(lat=19.076, lng=72.8777)


def api(path, actor=None, body=None, **headers):
    if actor:
        headers["Authorization"] = "Bearer " + actor["token"]
    raw = json.dumps(body, separators=(",", ":")).encode() if body is not None else None
    if raw:
        headers["Content-Type"] = "application/json"
    if path == "/payments/webhook":
        headers["X-Signature"] = sign_payload(secret, int(time.time()), raw)
    start = time.monotonic()
    with urlopen(Request(args.url + "/api" + path, raw, headers), timeout=30) as response:
        if path.endswith("/track"):
            for line in response:
                if line.startswith(b"data:"):
                    return json.loads(line[5:])
            raise ValueError("Missing SSE snapshot")
        data = json.load(response)
    latencies.append(time.monotonic() - start)
    return data


actors = api("/eval/actors", body=dict(riders=args.riders, customers=1, restaurants=1,
                                       near=near, rider_capacity=1))
customer, restaurant = actors["customers"][0], actors["restaurants"][0]
riders = actors["riders"]


def status(oid, actor, state):
    result = api(f"/orders/{oid}/status", actor, dict(status=state))
    if result["status"] != state:
        raise ValueError(result)


def create(i):
    data = dict(restaurant_id=restaurant["id"], delivery_lat=19.081, delivery_lng=72.88,
                items=[dict(item_name="Rice", quantity=1, unit_price=120)])
    oid = api("/orders", customer, data, **{"Idempotency-Key": str(uuid.uuid4())})["id"]
    api("/payments/webhook", body=dict(id=str(uuid.uuid4()), type="payment.succeeded",
                                      data=dict(order_id=oid, amount=120)))
    status(oid, restaurant, "ACCEPTED")
    status(oid, restaurant, "READY")
    if i == 0 and api(f"/orders/{oid}/track", customer)["order_id"] != oid:
        raise ValueError("Wrong stream")
    return oid


def ping(pair):
    i, rider = pair
    angle = i + time.monotonic() / 20
    api(f"/riders/{rider['id']}/location", rider,
        dict(lat=near["lat"] + .005 * math.cos(angle), lng=near["lng"] + .005 * math.sin(angle)))


def deliver(rider):
    path = f"/riders/{rider['id']}/offers"
    offers = api(path, rider)["offers"]
    if len(offers) > rider["capacity"]:
        raise ValueError("Capacity exceeded")
    for offer in offers:
        oid = offer["order_id"]
        if oid not in created:
            continue
        api(path + "/" + offer["offer_id"] + "/accept", rider, {})
        status(oid, rider, "PICKED_UP")
        status(oid, rider, "DELIVERED")
        final = api("/orders/" + oid, customer)
        if final["assigned_rider_id"] != rider["id"] or final["status"] != "DELIVERED":
            raise ValueError("Assignment mismatch")
        return oid


created, done = set(), set()
start = time.monotonic()
next_ping = start
with ThreadPoolExecutor(20) as pool, ThreadPoolExecutor(12) as producers:
    pending = []
    while len(done) < args.orders and time.monotonic() - start < args.seconds:
        if time.monotonic() >= next_ping:
            next_ping = time.monotonic() + 5
            list(pool.map(ping, enumerate(riders)))
        for future in pending.copy():
            if future.done():
                created.add(future.result())
                pending.remove(future)
        while len(created) + len(pending) < min(args.orders, len(done) + args.riders):
            pending.append(producers.submit(create, len(created) + len(pending)))
        for oid in pool.map(deliver, riders):
            if oid:
                if oid in done:
                    raise ValueError("Duplicate assignment")
                done.add(oid)
        time.sleep(.25)
elapsed = time.monotonic() - start
print(f"{len(done)}/{args.orders} delivered in {elapsed:.2f}s, {len(latencies)/elapsed:.1f} req/s, "
      f"HTTP p95 {sorted(latencies)[int(.95*len(latencies))]*1000:.1f}ms")
if done != created or len(done) != args.orders or elapsed > args.seconds:
    raise SystemExit("Delivery target missed")
