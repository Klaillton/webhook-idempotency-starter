# webhook-idempotency-starter

![Java 21](https://img.shields.io/badge/Java-21-orange)
![Spring Boot 3.5](https://img.shields.io/badge/Spring%20Boot-3.5-green)
![Status: pre-alpha](https://img.shields.io/badge/status-pre--alpha-lightgrey)

Spring Boot starter for webhook processing on the JVM. It verifies the provider's HMAC signature, deduplicates a delivery by its idempotency key and replays the stored response, inside your application's own Postgres transaction. A business write on that same transaction commits or rolls back with the idempotency record. An effect outside that transaction, such as a call to another service, can still happen more than once. There is no extra service to run.

> **Status:** pre-alpha (`0.1.0-SNAPSHOT`). The API is not stable and nothing is published to Maven Central yet. See the [roadmap](docs/ROADMAP.md) and the [open corrections for v0.1](docs/CORRECOES-v0.1.md).

## Why

Webhook providers retry. Without idempotency, a retried `payment.succeeded` runs your handler twice. Hosted platforms such as Svix, Hookdeck, Convoy and Hook0 solve this outside your app. This starter solves it **inside** your Spring Boot app, in the same transaction as your business write, so that write and the idempotency record commit or roll back together.

## How a delivery is handled

`POST /webhooks/{source}`. v0.1 accepts the sources `github` and `stripe`.

The idempotency key is the provider's own id. GitHub uses the `X-GitHub-Delivery` header. Stripe uses the top-level string field `id` in the event body. Neither source reads an `Idempotency-Key` header.

GitHub signs the raw body and does not sign `X-GitHub-Delivery`. A redelivery from GitHub repeats that header, so the key covers a legitimate retry. v0.1 does not also treat an identical body as the same delivery, because two different events can share the same bytes. A caller who already has a signed body can send it again with a new delivery id, and the handler runs again. Stripe's id sits inside the signed body, so a different id fails the signature.

| Situation | Response |
|---|---|
| Signature missing or invalid, or timestamp outside tolerance | rejected before any idempotency work |
| Idempotency key missing | `400` |
| First delivery | your handler runs; its response is stored in the same transaction |
| Retry of a completed delivery | `200` with the stored response; the handler does **not** run again |
| Same key, while the first transaction is still open | the caller waits; after that transaction commits, this one receives the stored response |
| Same key, different body | `422` |
| Handler throws | the transaction rolls back; a later retry can run |

HTTP `409` with `Retry-After` is the response for a row that is already stored as in progress with a live lease. On Postgres the intake writes that row in the handler's transaction and commits the row as completed, so a concurrent request waits instead of receiving `409`.

Signature verification ships for GitHub (`X-Hub-Signature-256`) and Stripe (`Stripe-Signature`). Request bodies are limited to 1 MiB by default. Stored response bodies are kept for 24 hours and idempotency records expire after 7 days. A cleanup job then deletes completed rows. Until that job removes the row, a retry still replays. After the row is gone, the next delivery runs the handler again. An in-progress row is not deleted.

## Quickstart

Not on Maven Central yet. Install it locally first with `./mvnw -B -ntp install`, then add:

```xml
<dependency>
    <groupId>io.github.klaillton</groupId>
    <artifactId>webhook-idempotency-spring-boot-starter</artifactId>
    <version>0.1.0-SNAPSHOT</version>
</dependency>
```

Your app needs a Postgres `DataSource` and Flyway; the starter's migrations create its table.

Implement one handler:

```java
@Component
public class PaymentWebhookHandler implements WebhookHandler {

    private final JdbcTemplate jdbc;

    public PaymentWebhookHandler(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public WebhookResult handle(WebhookEvent event) {
        jdbc.update(
                "INSERT INTO webhook_effect (source, key) VALUES (?, ?)",
                event.source(),
                event.key());
        return new WebhookResult("{\"accepted\":true}".getBytes(StandardCharsets.UTF_8));
    }
}
```

That insert joins the intake transaction. The sample app creates `webhook_effect`, with `UNIQUE (source, key)`, in its own Flyway migration. The starter's migrations stay on `idempotency_record`. A call to another service does not join the transaction.

Configure one entry per provider:

```yaml
webhook:
  idempotency:
    lease: 2m
    timestamp-tolerance: 5m
    sources:
      github:
        secrets:
          - key: ${GITHUB_WEBHOOK_SECRET}
      stripe:
        secrets:
          - key: ${STRIPE_WEBHOOK_SECRET}
```

Never commit real secrets; load them from the environment. The [`sample-app`](sample-app) module is a runnable example with Cucumber end-to-end tests.

## Planned for v0.1

- Read-only `GET /admin/idempotency/{source}/{key}` to inspect a key's state (secured, no payloads).
- Docker Compose demo (Postgres + sample app).

Later (v0.2): admin reprocess, a webhook simulator and an outbox for outbound delivery.

## Modules

| Module | Purpose |
|---|---|
| `core` | Idempotency, HMAC verification (GitHub/Stripe) and response replay, no Spring or JDBC |
| `starter` | Spring Boot auto-configuration, HTTP endpoint, Postgres store, Flyway migrations |
| `sample-app` | Runnable demo app and end-to-end tests |

## Build

Requirements: Java 21 and a running Docker (tests use Testcontainers for Postgres).

```bash
./mvnw -B -ntp verify
```

Without Docker the integration tests fail. Do not skip them with `-DskipTests`: only exit code 0 counts.

The build also runs ArchUnit, PIT mutation testing and a CRAP score check.

## Documentation

- [Roadmap](docs/ROADMAP.md)
- [Architecture](docs/ARCHITECTURE.md)
- [Architecture decisions](docs/adr)
- [API contract](openapi/openapi.yaml)

## Contributing

Contribuições só mediante pedido direto ao autor e contrato de cedência de direitos na forma exigida por lei.

## Support

Need help adopting this in a production fintech or payments system in the EU? Commercial setup and support will be available. Open an issue for now.

## License

Copyright (c) 2026 Klaillton Santos. All rights reserved.

No open-source license has been granted yet. A license will be chosen before the first public release.
