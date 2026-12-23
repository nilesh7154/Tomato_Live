# Tomato Live

Nilesh Vasant Rathod · India AI Open Round 2 · Backend

Java 21 and Spring Boot 3 serve an authenticated delivery API. PostgreSQL stores orders and payments. Redis GEO indexes moving riders. RabbitMQ dispatches ready orders. See [architecture and diagrams](ARCHITECTURE.md), [requirements](REQUIREMENTS.md) and [walkthrough](WALKTHROUGH.md).

## Start locally in PowerShell

Install JDK 21, Maven 3.9, Docker Desktop with Linux containers and Python 3. Run from the repository root. Use a fresh local database for simulations.

```powershell
docker compose up -d --wait postgres redis rabbitmq
$env:PORT='8081'
$env:EVAL_ENABLED='true'
$env:PAYMENT_WEBHOOK_SECRET=python -c "import secrets; print(secrets.token_hex(32))"
Set-Location backend
mvn spring-boot:run
```

Open [health](http://localhost:8081/actuator/health) and [Swagger](http://localhost:8081/docs). Maven reads shell variables. Compose reads .env. PostgreSQL listens locally on 5433, Redis on 6379 and RabbitMQ on 5672. The management console uses 15672. Enable actor creation only for isolated tests or evaluation. Use the competition webhook secret only on the evaluation deployment.

## Exercise the API

Import [the collection](docs/Tomato.postman_collection.json) and set the Postman environment variable PAYMENT_WEBHOOK_SECRET to the same value as the server. Run requests individually. Ping every five seconds. Poll until an offer arrives and accept within 30 seconds. Keep the stream open in another tab.

For normal signup POST /api/auth/register with email, password, fullName and role. POST /api/auth/login with email and password. Send the returned token as Authorization Bearer on protected routes. GET /api/auth/me checks identity.

For evaluation use the requests below. Replace IDs with returned UUIDs. Use the matching customer, restaurant or rider token. Send JSON with Content-Type application/json.

| Method and path | Body or headers |
|---|---|
| POST /api/eval/actors | `{"customers":1,"restaurants":1,"riders":1,"near":{"lat":19.076,"lng":72.8777},"rider_capacity":1}` |
| POST /api/riders/{id}/location | `{"lat":19.076,"lng":72.8777}` |
| POST /api/orders | Send Idempotency-Key with a fresh UUID and `{"restaurant_id":"UUID","items":[{"item_name":"Rice","quantity":1,"unit_price":120}],"delivery_lat":19.081,"delivery_lng":72.88}` |
| POST /api/payments/webhook | Use the signing command below with the actual order total |
| POST /api/orders/{id}/status | Restaurant sends `{"status":"ACCEPTED"}` then READY |
| GET /api/riders/{id}/offers | Read offers[].offer_id and order_id |
| POST /api/riders/{id}/offers/{offerId}/accept | No body. Assigned rider then posts PICKED_UP and DELIVERED via status |
| GET /api/orders/{id} | Check id, status, total and history |
| GET /api/orders/{id}/track | Accept text/event-stream. Reconnect with the bearer token for a fresh snapshot |
| POST /api/support/ask | `{"order_id":"UUID","question":"Why is my order late?"}` |

```powershell
python simulator/mock_payment_webhook.py --base-url http://localhost:8081 --order-id $orderId --amount 120
curl.exe -N -H "Authorization: Bearer $token" -H "Accept: text/event-stream" "http://localhost:8081/api/orders/$orderId/track"
```

The signer sends payment.succeeded with data.order_id and data.amount. X-Signature contains t and v1. HMAC-SHA256 covers Unix seconds, a dot and the exact body bytes. Default tolerance is 300 seconds.

## Verify

From backend with Docker running, use disposable infrastructure.

```powershell
mvn test
mvn "-Dtest=SimulationIT" -Driders=100 -Dorders=200 -Dseconds=300 test
mvn "-Dtest=SimulationIT" -Driders=100 -Dorders=300 -Dseconds=120 test
```

Alternatively from the root against a running isolated evaluation server with the same secret in your shell, run `python simulator/run.py` or `./load-tests/run.ps1`. These create persistent records. The timed window starts after actor provisioning. Orders use a bounded number of concurrent in-flight deliveries. p95 excludes SSE and includes provisioning. The script checks observed offers and final assignments. Database constraints and integration tests cover transactional races.

## Deployment

For a Linux VPS use the [release guide](deploy/README.md). Run `mvn package` from backend, then `python deploy/package.py` from the root using Python 3.11 or newer. Upload the resulting backend/target/Tomato-Live-VPS.tar.gz. The release uses the production profile and Caddy for HTTPS.

Copy .env.example to .env and supply distinct random JWT_SECRET (at least 32 bytes) and PAYMENT_WEBHOOK_SECRET. Replace development database and broker credentials. Use `docker compose --profile app up -d --build` for local container rehearsal. Production requires a private database, broker and Redis network. Remove infrastructure port publishing on shared hosts. The bundled Redis service uses no password. Use an authenticated managed service in production. Terminate TLS at a proxy, disable buffering for SSE and allow idle time above 15 seconds. Check /actuator/health and /docs on the public host before submission.

See [production configuration](backend/src/main/resources/application-prod.yml) and [.env.example](.env.example). AI_API_KEY enables Spring AI. AI_BASE_URL and AI_MODEL select an OpenAI-compatible service when running via Maven. Questions go to that provider. Without a key or on provider failure the API returns a local summary. Tool selection is model-assisted and final prose comes from server templates. No live endpoint or live provider verification is recorded here.
