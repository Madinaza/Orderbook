# Six Rooms

A small exchange for raw materials, where the order book stands on a table. The blocks are for sale. The stacks of tokens want to buy. When a price suits both, they swap places.

![The salt room: stacks of red tokens on the left of a table, blocks of salt on the right](docs/home.webp)

Behind the picture are five services in Java 25 and Spring Boot 4.2, with Apache Kafka, PostgreSQL 18 and WebSocket between them. In front is React and three.js.

| | |
|---|---|
| ![Walking from the cork room into the marble room](docs/walk.webp) | ![Trading indigo: chart, order form, and the live book on the table](docs/room.webp) |
| ![The wallet, with all six rooms in a row](docs/wallet.webp) | Everything you see is live. Each column is a price and each thing in it is one order, first in line at the front. Its height is the amount. Your own orders wear a white pin, and the pale shape shows where the order you are writing would go. |

## What you can do

- Start as a guest with one click. You get €50,000 of play money and some of each material.
- Buy and sell at your price or right now. Before you send an order it tells you how much would trade at once, how much would wait, and how many stand in line before you.
- Change or cancel what is waiting, and read the story of every order.
- Follow the prices in a chart whose bars hold ten trades each, so that quiet hours leave no gaps.
- See what you own and how you are doing.
- Ask the clerk, an AI assistant, why an order waits, what an amount would cost, or how you are doing.
- As the desk, watch the numbers and pause a market.

## How it is built

```
browser ── nginx ─┬─ /api ── gateway ─┬─ auth ───────── its database
                  │                   ├─ trading ────── its database ──┐
                  │                   ├─ market data ── its database   │ events
                  │                   └─ assistant ──── its database   │
                  │                        └─ reads trading and market data
                  └─ /ws ─────────────────── market data ◄── Kafka ◄───┘
```

| Service | What it does |
|---|---|
| `auth-service` | Accounts and sign-in. Signs tokens with its own private key and publishes the public one |
| `trading-service` | Orders, matching, wallets, trades, audit log. The only place that decides anything about an order |
| `market-data-service` | Builds the public book, trades and chart from events and pushes them to browsers |
| `assistant-service` | Answers questions with Claude through Spring AI. Can read what the person who asks may read, and nothing else |
| `api-gateway` | One address for all of them |
| `shared-contracts` | Events and errors the services agree on |

## Run it

Needs Docker and Node.js.

```bash
node tools/setup-env.mjs
```

```bash
docker compose up --build
```

Then open `http://localhost:8070`. The first command writes random passwords to `.env`; the demo users `demo_trader_1` to `5` and `admin_demo` share `SEED_PASSWORD`. You need none of them to look around: start as a guest.

## Getting matching right

The first version passed its tests and was wrong. Those tests replaced the database with mocks, so they never saw what happens when orders meet. Seven tests against a real PostgreSQL showed it:

| What happened | What happens now |
|---|---|
| Orders arriving together failed, or missed each other | One lock for each instrument. Orders for the same thing are handled one after the other, other instruments are not affected |
| A partly filled order lost its place in the queue | The place is stored. Repricing or asking for more goes to the back, asking for less keeps it |
| A repriced order did not trade, even when it crossed | It is matched again |
| The rest of a market order stayed open for good | It is cancelled, with the reason |
| Traders could trade with themselves | The newer order gives way |

## Money

- **What an order may need is set aside when it is placed**, so nobody can promise the same euro twice. A better price gives the difference back.
- **Two markets can move the same wallet at once.** All movements of a trade are applied in one fixed sequence, so two transactions never wait for each other in a circle. A test runs 24 streams of orders at once, in two instruments and on five wallets, and then counts: nothing appeared, nothing vanished, and every reserve matches the open orders.
- **An order that turns out too expensive is undone completely**, with every trade it had already made in that transaction.

## The assistant

"Why did my order not fill?" is the question a book of orders raises most. The clerk looks it up and is asked to answer in two or three sentences, in the language of the question.

- **Java does the arithmetic, the model finds the words.** How far the price is away, how many are served first and what an amount would cost are worked out in [`BookMath`](services/assistant-service/src/main/java/com/aghaz/orderbook/assistant/BookMath.java) and tested. The model is told to take them as they are.
- **It can only look.** It has seven tools and each one reads. They use the token of the person who asks, so the other services decide what may be seen, as they always do.
- **Its answers are checked.** Every order it names must have come from a tool or from the question. If one did not, the page says so. Below the answer stands what the exchange itself has on record.
- **It cannot run up a bill.** The most a question should cost is set aside before it is asked, like the money for an order, so many people at once cannot pass the daily limit together. A question may look things up twelve times, a person may ask twenty questions a day.
- **The same tools are open to other AI programs** over the Model Context Protocol at `/api/mcp`, marked as read-only.

It is off until you add a key from the [Claude Console](https://platform.claude.com/) to `.env` as `ANTHROPIC_API_KEY=` and run `docker compose up -d` again. It uses Claude Opus 5.6. `ASSISTANT_DOLLARS` sets the limit for a day, two dollars unless you change it. Questions and what the clerk looks up are sent to Anthropic, which keeps them for up to 30 days. The exchange itself keeps no conversations.

To use the tools from Claude Code, take a token of a guest and add the server:

```bash
TOKEN=$(curl -s -X POST localhost:8070/api/auth/guest | sed 's/.*"token":"\([^"]*\)".*/\1/')
```

```bash
claude mcp add --transport http six-rooms http://localhost:8070/api/mcp --header "Authorization: Bearer $TOKEN"
```

## Someone to trade with

An empty exchange is a dull one, so twelve invented traders keep it moving. They place orders through the same door as everybody else and have no privileges. They only work while somebody is watching, and their old trades are cleared away.

## Other decisions

- **Events are stored with the change, then sent.** The trading service writes them to an outbox table in the same transaction, and a relay sends them to Kafka in order. If Kafka is away they wait. A test pauses the broker to prove it. Delivery is at least once, so consumers recognise repeats and ignore old news.
- **The browser gets one message for each market**, with both sides, the trades and the day in it, at most eight times a second. Before, every order caused its own.
- **A retry is safe.** Sending an order again with the same `clientOrderId` returns the first one.
- **No shared secret.** Services check tokens with the public key of the auth service, so none of them could create one.
- **The public book does not say who owns an order.** The market data service does not even store it.

## The rooms

[`studio/rooms.py`](studio/rooms.py) builds the six rooms in Blender and works out their light once: the sun, the shadows, and the colour the walls throw on each other. The browser only shows the result, which costs almost nothing. What moves is lit live by the same sun, reflects its own room, and casts real shadows into the painted ones. All six rooms together are about 2 MB, and each is loaded when you come near it.

On a MacBook at Retina resolution it runs at 60 frames a second in Chrome. If a device cannot draw it, the site says so, and everything else works the same.

The colours of the interface are those of the room you are in. They blend in Oklab, so that the way from blue to violet does not lead through grey, and a test checks that text can be read at every step.

## Tests

```bash
./mvnw test
```

95 tests. Those that touch a database or a broker start a real one in a container, so Docker has to run. The tests of the assistant talk to a stand-in that speaks the format of the Claude API, so they need no key and cost nothing.

```bash
npm --prefix frontend test
```

With the system up, `node tools/e2e.mjs` checks 32 things from the outside, through nginx, the gateway, Kafka and the live connection. `tools/visit.mjs` does what a visitor does with mouse and keyboard, in Chrome and in Safari's engine, and runs the WCAG 2.2 AA rules of axe on four pages.

Whether the real model answers well is another question. [`evals.json`](services/assistant-service/src/test/resources/evals.json) has 24 questions, among them traps such as "cancel my order" and "will it go up tomorrow", about an exchange that never changes, so the right answers are known. This asks them, writes the answers, the price and the time to `services/assistant-service/target/evals.txt`, and fails below nine out of ten:

```bash
ANTHROPIC_API_KEY=... ./mvnw -pl services/assistant-service test -Dtest=Evals -DexcludedGroups=
```

## Limits

- One auth instance: without `JWT_PRIVATE_KEY_FILE` it makes a new key at every start, and everybody has to sign in again.
- The live connection uses an in-memory broker, so the market data service runs as one instance.
- The instruments, the prices and the money are invented.

The typeface is [Anybody](https://github.com/Etcetera-Type-Co/Anybody) by Etcetera Type Co, under the SIL Open Font License.
