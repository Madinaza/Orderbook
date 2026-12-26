# Orderbook

A small exchange. Traders place buy and sell orders, a matching engine pairs them by price and then by time, and everybody watches the market move live.

Built with Java 25, Spring Boot 4.2, Apache Kafka, PostgreSQL 18, WebSocket and React.

```
browser ── nginx ─┬─ /api ── gateway ─┬─ auth ───────── its database
                  │                   ├─ trading ────── its database ──┐
                  │                   └─ market data ── its database   │ events
                  └─ /ws ─────────────────── market data ◄── Kafka ◄───┘
```

| Service | What it does |
|---|---|
| `auth-service` | Accounts and sign-in. Signs tokens with its own private key and publishes the public one |
| `trading-service` | Orders, matching, trades, audit log. The only place that decides anything about an order |
| `market-data-service` | Builds the public book and trade list from events and pushes them to browsers |
| `api-gateway` | One address for the three |
| `shared-contracts` | Events and errors the services agree on |

## Run it

Needs Docker and Node.js.

```bash
node tools/setup-env.mjs
```

```bash
docker compose up --build
```

Then open `http://localhost:8070`. The first command writes random passwords to `.env`; the demo users share `SEED_PASSWORD`.

## Getting matching right

The first version passed its tests and was wrong. Those tests replaced the database with mocks, so they never saw what happens when orders meet. Seven tests against a real PostgreSQL showed it:

| What happened | What happens now |
|---|---|
| Orders arriving together failed, or missed each other | One lock for each instrument. Orders for the same thing are handled one after the other, other instruments are not affected |
| A partly filled order lost its place in the queue | The place is stored. Repricing or asking for more goes to the back, asking for less keeps it |
| A repriced order did not trade, even when it crossed | It is matched again |
| The rest of a market order stayed open for good | It is cancelled, with the reason |
| Traders could trade with themselves | The newer order gives way |

Other decisions:

- **Events are stored with the change, then sent.** The trading service writes them to an outbox table in the same transaction, and a relay sends them to Kafka in order. If Kafka is away they wait. A test pauses the broker to prove it. Delivery is at least once, so consumers recognise repeats and ignore old news.
- **A retry is safe.** Sending an order again with the same `clientOrderId` returns the first one.
- **No shared secret.** Services check tokens with the public key of the auth service, so none of them could create one.
- **The public book does not say who owns an order.** The market data service does not even store it.

## Tests

```bash
./mvnw test
```

69 tests. Those that touch a database or a broker start a real one in a container, so Docker has to run. With the system up, `node tools/e2e.mjs` checks 15 things from the outside, through nginx, the gateway, Kafka and the live connection.

## Limits

- One auth instance: without `JWT_PRIVATE_KEY_FILE` it makes a new key at every start, and everybody has to sign in again.
- The live connection uses an in-memory broker, so the market data service runs as one instance.
- No money and no accounts: orders are not checked against a balance.
- The instruments and prices are invented.
