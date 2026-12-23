# Tomato Live architecture

One Spring Boot process hosts the HTTP API, RabbitMQ consumers and scheduled jobs. This lets an order change and its outbox write share a PostgreSQL transaction. Flyway owns the schema. Hibernate validates it at startup.

## Data model

```mermaid
erDiagram
    USERS ||--o| CUSTOMERS : identifies
    USERS ||--o| RIDERS : identifies
    USERS ||--o| RESTAURANTS : identifies
    CUSTOMERS ||--o{ ORDERS : places
    RESTAURANTS ||--o{ ORDERS : prepares
    ORDERS ||--|{ ORDER_ITEMS : contains
    ORDERS ||--|{ ORDER_STATUS_HISTORY : records
    ORDERS ||--o| PAYMENTS : receives
    ORDERS ||--o{ DISPATCH_OFFERS : generates
    RIDERS ||--o{ DISPATCH_OFFERS : receives
    ORDERS ||--o| RIDER_ASSIGNMENTS : has
    RIDERS ||--o{ RIDER_ASSIGNMENTS : fulfills
    ORDERS ||--o{ SUPPORT_LOGS : concerns
```

Idempotency keys scope a request fingerprint to one customer. A repeat returns the original order. A changed payload conflicts. Webhook events deduplicate provider IDs separately. The payment service authenticates the exact bytes and timestamp before applying the matching amount. The orders table remains the current state, and history records the changes.

## Order lifecycle

```mermaid
stateDiagram-v2
    [*] --> PLACED
    PLACED --> ACCEPTED : paid
    ACCEPTED --> READY
    READY --> PICKED_UP : assigned
    PICKED_UP --> DELIVERED
    PLACED --> CANCELLED
    ACCEPTED --> CANCELLED
    READY --> CANCELLED
    PICKED_UP --> CANCELLED : admin only
```

Customers can cancel before READY. Restaurants can cancel before pickup. Admins can cancel any nonterminal order. Riders cannot cancel. Conditional release updates prevent double decrements.

## Dispatch

```mermaid
sequenceDiagram
    Restaurant->>OrderService: READY
    OrderService->>Postgres: Commit order, history and outbox
    OutboxPublisher->>RabbitMQ: Publish with confirm
    RabbitMQ->>DispatchWorker: Deliver ready message
    DispatchWorker->>Redis: Nearby online riders
    DispatchWorker->>Postgres: Lock order, reserve slot and create pending offer
    alt Accepted before expiry
        Rider->>Postgres: Via API, lock and validate offer, assign rider
    else Expired
        Scheduler->>Postgres: Release reservation and request redispatch
    end
```

Redis queries happen before acquiring database locks. The default search expands from 5 to 12 km. A conditional rider update guards capacity across orders. A unique pending offer per order and unique assignment prevent double allocation. Expiry is checked at acceptance even between scheduler runs. Retries are bounded. Inspect exhausted orders and dead letters when capacity or dependencies recover. A crash between publish and marking the outbox can duplicate delivery. Database checks make reprocessing safe.

## Tracking and support

GPS writes update Redis GEO, a timestamp index and rider hashes. Server time determines freshness. At 60 seconds without a ping a rider is offline. Local events and Redis Pub/Sub notify tracking subscribers. Heartbeats reconcile missed changes with persisted state. Reconnecting creates a new snapshot without historical replay. Terminal streams omit rider coordinates.

EtaCalculator rounds up straight-line travel minutes at 25 km/h. Before pickup it includes travel to the restaurant and 4 minutes for pickup. PLACED and ACCEPTED add 8 minutes for preparation. The delivery buffer is 2 minutes. Road traffic and route geometry are unknown.

OrderTools binds each question to an authenticated owner and order. Spring AI selects tools. The server renders verified facts and ignores free-form provider text. Stage descriptions cannot establish traffic or kitchen delays. Support logs contain questions and answers. Restrict access and set a retention policy before deployment.

For higher volume monitor queue age, retry counts, row contention and active streams. Scale consumers gradually. The current subscriber registry scans local orders on each ping. Index it by rider and measure database refresh traffic before increasing concurrency. A load test is required to establish capacity.
