# Technical walkthrough

Start by opening Swagger and the [Postman collection](docs/Tomato.postman_collection.json). Create actors, place an order, retry the same key and show the same ID. Try accepting before payment. Sign the webhook and retry acceptance. Mark READY, accept the offer and open tracking. Ping the rider, ask support, pick up and deliver.

| Interview question | Explain using the implementation |
|---|---|
| Why can two workers race safely? | DispatchReservationService locks the order and conditionally updates rider capacity. The database also enforces uniqueness. Different JVMs share those rules. |
| What happens at 30 seconds? | OfferAcceptanceService checks expiry under a transaction. A late request fails even if the scheduler has not run. OfferExpirationService releases reserved capacity so dispatch can try again. |
| Why RabbitMQ? | READY commits quickly. The broker lets workers process a backlog independently of HTTP. Delayed retries give riders time to become available. |
| What happens after a crash? | An outbox row survives a failed publish. Publisher confirms and leases support retries. Unacknowledged deliveries can repeat, so consumers must check existing offers and assignments. |
| Why two data stores? | Redis supports radius queries and frequent volatile pings. PostgreSQL enforces durable ownership, payment and capacity constraints. |
| How do you stop payment replay? | PaymentWebhookSignature verifies the signed timestamp and bytes. A unique event ID prevents duplicate effects inside the allowed window. |
| How do you ground AI? | OrderTools holds the order and caller. Each method rechecks access. SupportService uses the tracking snapshot, omits stale coordinates and never displays unrestricted model output. |
| Why SSE? | The rider sends ordinary HTTP updates. The customer needs a downstream stream with periodic heartbeats. Reconnection fetches the latest state. |
| Can this handle 50,000 daily orders? | That averages 0.58 orders per second. Measure peak throughput, p95, queue age and database saturation separately. A daily average cannot establish burst capacity. |

For a failure demo, stop sending pings for 60 seconds in an isolated environment and check freshness. For a concurrency demo, run DispatchIntegrationTest and show the reservation bounds and unique indexes in the migration.
