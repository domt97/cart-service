# cart-service — Cart bounded context

Part of the OMS. System-wide map, rules and other services: **`oms-workspace`** (https://github.com/domt97/oms-workspace
— `CLAUDE.md`, `architecture/`). The design of this service is ADR 0011; its rules are BR-CRT-01..09 and BR-USR-02; its flow
and races are `architecture/flows/cart.md`; its contract is `architecture/integration.md`, *REST — cart-service*. How much
review a change gets: workspace `CLAUDE.md` → *Review policy*. Branches, CI and oms-core releases: workspace
`architecture/delivery.md`.

**State:** ADR 0011, part A, is complete here: the cart, its page and the housekeeping. So is this service's side of the real checkout (part B): start it, send it,
end it, and follow up one without an answer. **New checkouts are switched off** (`CHECKOUT_ENABLED`, default `false`) until the go-live gates are met.

## Owns

The server cart: at most one live cart per customer, with items of several stores. Postgres DB `cart`, schema `cart` (V1, V2):

| Table | Holds |
|---|---|
| `carts` | customer, status (`ACTIVE`, `CHECKING_OUT`, `CHECKED_OUT`, `ABANDONED`), `version` (+ 1 with every change of the lines, and when a refused checkout opens the cart again), last activity, closing time |
| `cart_lines` | one row per item (store + SKU) with quantity 1–99, the shopper's note, and the names, photo and price of the time it was added |
| `cart_add_keys` | the `Idempotency-Key` of each successful add with its content, kept 24 hours |
| `cart_checkouts` | one row per checkout (cart + version): what was sent, only while it is open because it holds the address, then the outcome |
| `outbox_events` | transactional outbox; stays empty, rows are inserted and deleted in one transaction |

`debezium_heartbeat` in the same schema belongs to the connector: `development`'s SQL script creates it, not Flyway.

- `customer_id` is the `sub` of the customer's token (`CustomerId`). Customer-owned data: **no merchant owns a cart**; the
  `merchant_id` of a line only names the store's merchant. A request reads and writes by `customer_id`, or by the id of a cart it read that way; only the
  jobs and the answers of order-service, which name customer, cart and version, come without a customer's token.
- **One open cart per customer** (`ACTIVE` or `CHECKING_OUT`) is `uk_carts_open` (partial unique index), never a check in code. `uk_carts_live` (`ACTIVE`
  only) is there for instances older than V2 and is dropped later. The insert of a first cart keeps `ON CONFLICT … WHERE status = 'ACTIVE'`: both
  indexes then decide without an error (`OneOpenCartIT`); with the wider predicate `uk_carts_live` would raise one.
- **`closed_at`** of an `ABANDONED` cart = `last_activity_at` + 168 hours, whoever closes it; of a `CHECKED_OUT` one the time of the final outcome. Hours, not `'7 days'`: that would shift with a clock
  change of the session's time zone.

## Changing the cart
`/v1/cart/me`: `GET /summary`, `POST /lines`, `PUT` and `DELETE /lines/{lineId}`, `POST /clear`. `domain/model/Cart` decides (99 per line, 100
lines, 10 stores, whether anything changed); the services only load, call it and save.

- **Transactions** (`CartTransactions`: READ COMMITTED, 5 s), not `@Transactional`: an add asks stores-service between two of them and
  holds no connection meanwhile (`ConnectionUseIT`).
- **`CartRepository.lockLive`** is the first step of every write (a checkout reads first, below): it locks the live cart, or closes it when it is overdue. A refusal
  must then be thrown **after** the commit, or the cart is open again (`SetQuantityService`). The lines are read in a second
  statement, after the lock.
- **While an order is being placed** (`CHECKING_OUT`) the cart is live but cannot change: every method of `Cart` refuses first with `CHECKOUT_IN_PROGRESS`, also
  one that would change nothing. Only the repeat of an add that worked is answered as usual. Such a cart is never overdue or stale, so no job, page or
  write closes it.
- **The database's clock decides** (`now()`): overdue is `ACTIVE` and `last_activity_at <= now() - 168 hours`, everywhere the same.
- **Only a real change** raises the version and renews the 7 days. `CartRepository.save` refuses a cart that was not locked.
- **An add** (`AddLineService`): key → stores-service → `CHECKOUT_IN_PROGRESS` → limits. The key is taken in the transaction that writes the line, so a refused add
  leaves it free. A lost race (another first add, a key or cart that vanished) rolls back and runs once more, then `CART_BUSY`.
- **Lock order:** the key, then the cart. Every other write locks only the cart.
- **The note** (BR-CRT-09, `Note`): PUT without `note` keeps it, null or blank removes it (`NoteChange`), and it changes together with the quantity, with one new
  version. Another note must raise the version, or order-service answers `CONTENT_MISMATCH`. An add keeps it.
- A code that has moved to another product: the line takes the new product and only the added quantity, and loses its note (a safety net; BR-CAT-09
  prevents it today).
- **Refusals** are `CartRefusedException(Refusal)`; the enum names are the API's codes (renaming one is BREAKING), and
  `CartExceptionHandler` gives each its status and text.
- **Numbers in bodies** are `JsonNode`s: Jackson would turn 1.5 into 1. `CartRestMapper` reports all wrong values at once.

## The cart page
`GET /v1/cart/me` (`GetCartService`): read the cart → commit → ask both services → `domain/model/CartPage` makes the flags and the money.

- **Opening it is activity**, noted at most once an hour (`OpenCart.stale`), so most views write nothing. The version stays.
- The cart and its lines are read in **one statement**: a version never comes with the lines of another moment. When the job, a
  checkout or another device is faster than the page's own write, it reads once more, then `CART_BUSY`.
- **The page is always answered**, whatever the other services do. A fact that is unknown never blocks, and is never shown as "not found",
  "open" or "sold out".
- The flags follow order-service's `QuoteReasonMapper`, and `CurrencyRules` is a copy of its class: a rule that changes there changes here. The names in
  `StoreFlag` and `LineFlag` are the API's codes (renaming one is BREAKING).
- `PRICE_INVALID` blocks: stores-service answered, but `ItemSnapshot` refuses the price, currency or a text, so waiting does not help. `PRICE_UNKNOWN` only
  means that it did not answer, or left out the item or a field it always has.
- **`pricesDigest`** (`PricesDigest`, BR-CRT-08): one hash of cart, version and each line's quantity, current price and currency; null for an empty cart, or when a line's price is
  not the one of now (`CartPage.Line.current`, never the flags: a missing stock record says nothing about the price). The checkout compares it.
- Money (BR-ORD-04): each line is rounded HALF_UP to the currency's minor units, then added. `availableQuantity` is told only up to 5 (BR-CAT-04).
- `closedCart`: only without a live cart, for the newest closed one, if the 7 days closed it (not an order), it had items and that was less than 30 days ago.

## Housekeeping
`HousekeepingJob`, every 5 minutes on every instance (`app.housekeeping`; `HOUSEKEEPING_ENABLED=false` switches it off): closes overdue carts,
deletes carts closed 30 days ago, ordered ones too, with their lines and checkouts, deletes keys of 24 hours, and checkouts decided 30 days ago whose cart lives on.
- Batches of 500 rows (100 carts to delete), each its own transaction of 10 s, at most 20 per step and run; what is left waits for the next run. The steps are
  independent. At shutdown the running batch is the last one.
- Rows are picked with `FOR UPDATE SKIP LOCKED`: instances share them and nobody waits. No lock is needed around the job.
- Nothing depends on the job being on time: every call treats an overdue cart as closed. `OldestOverdueGauge` shows when it falls behind, also with the
  job switched off.

## Starting a checkout
`POST /v1/cart/me/checkout` (`StartCheckoutService`): the cart is locked and one `PlaceCheckout` sent. `GET` on the same path (`GetCheckoutService`) tells the customer's newest checkout, for 30 days
after its end. Both answers carry `customerId`; GET also when there is no checkout. The order of the refusals is the contract's; `StartCheckoutServiceTest` has one test per neighbouring pair.

- **Two transactions**, and between them both services without a connection (2 s, as the page). The second one locks the cart and checks again what may have changed.
- **The first one reads the cart, then the stored checkout, then decides**, without a lock. Never the other way round: each statement sees its own moment, so a first press that commits in
  between would make the second one hear `CART_CHANGED` although its order exists (`StartCheckoutRaceIT`). Every other change of the lines locks the cart before it decides.
- **A repeat** is the same customer, cart and version: it starts nothing and gets the first request's state. While it is open, other delivery data are refused
  (`CHECKOUT_CONTENT_CHANGED`); they are compared in the database, so a stored address never comes back into this service. Quotes and digest are not compared.
- **`CheckoutRepository.start`** writes everything in one transaction: the cart → `CHECKING_OUT`, the row with `content`, and the first send. That is the SQL of the re-send limited to this key, so
  every send says the same.
- **`Delivery`** has exactly the limits of order-service (BR-ORD-15): what that one refuses is stored there for good. A limit that changes there changes here. A blank optional field counts as absent.
- **The switch** (`CheckoutConfig`): off means 503 `CHECKOUT_NOT_OPEN` for a new checkout; a repeat and GET are still answered, and the answers and the job go on. The service **does not start** when
  the checkout is on and `CHECKOUT_REPLIES_ENABLED` or `CHECKOUT_JOB_ENABLED` is off: a cart could stay locked for ever. Before it is switched on, order-service must handle `PlaceCheckout`
  (ADR 0011, *Switches*); this service cannot see that.
- Refusals that may follow the closing of an overdue cart are thrown after the commit.

## The end of a checkout
order-service answers every checkout with one final outcome (ADR 0007). `ApplyCheckoutOutcomeUseCase` applies it in one transaction:
- **The cart's row decides who is first**: its update asks for id, customer, version and `CHECKING_OUT`. `Placed` → `CHECKED_OUT`; `Rejected` → `ACTIVE`, version + 1, 7 new days. Then
  its open row in `cart_checkouts` gets the outcome and loses `content` (the address). Lock order: the cart, then its checkout.
- No such cart: `DUPLICATE` (the normal answer to a copy), `CONTRADICTION` (another outcome is stored: ERROR, needs a person), `UNKNOWN`. Nothing is changed.
- **Only an outcome opens a cart, never time alone**: the customer could order the same things twice.

`CheckoutReplyConsumers` reads `CheckoutPlaced` and `CheckoutRejected` (groups `cart-checkout-placed`, `cart-checkout-rejected`):
- The ids, the version and the orders are strict: a wrong one goes to `<topic>.DLT`. **The reasons of a refusal are lenient**: a detail that cannot be read is left out and an
  unknown code is kept, both counted, or one bad detail in a final answer would keep the cart locked.
- `CONTENT_MISMATCH`, or a refusal without `checkoutId`, is no outcome and never applied.
- `KafkaErrorHandlingConfig`: what can never work → DLT at once; the database server is the problem (no connection, no room, memory or I/O) → again without limit; anything else 6 times in 35 s, then the DLT. Its log lines never hold a
  message of another class than `InvalidCheckoutOutcomeException`, which names a field. Keep `setLogLevel(DEBUG)`: else Spring Kafka logs every failure with all messages.
- `CHECKOUT_REPLIES_ENABLED=false` is for a local run without Kafka; it is not the switch of the checkout, which must be off then. With a broker that is down the service starts, up to 20 s
  later; with a broker **name that cannot be resolved** (a stopped container) it does not start.
- The two dead-letter topics are created at the start only. After a start without Kafka restart the service once Kafka is back: where the broker does not create topics by itself, a
  record that can never work would else be tried for ever and hold up its partition.

## A checkout without an outcome
`CheckoutJob`, every 10 s on every instance (`app.checkout.job`), so that a lost message never keeps a cart locked. Each run has its own requestId; the two steps are independent:
- **Send again** (`CheckoutRepository.sendDue`): the same command 1, 2 and 4 minutes after the first time. One SQL statement builds it in the database from `content`
  (exactly `{delivery, stores}`), writes it to `outbox_events` and sets the next time; a second one deletes it there. So the address never comes back into this service, and a field
  that this version does not know is sent too. `requestedAt` stays the same, or order-service could not tell how old the command is. Batches of 50, 20 at most.
- **Ask** (`by-key/expire`), from 11 minutes on, when order-service's 10 minutes for a new command are over: it tells the outcome, or ends the checkout for good. One at a time: take the row and set its next time (1 minute, from
  15 minutes of age on 5), commit, call without a connection (5 s with the token), apply. `PENDING` changes nothing. No usable answer changes nothing either and
  **ends the run**, so while order-service is down each run tries one, and one bad row never blocks the others. No question starts later than 30 s after the first one of a run.
- The answer is read as strictly as a reply (`OrderCheckouts`); applying it is the same use case, so it does not matter which one comes first.
- Rows are taken with `FOR UPDATE SKIP LOCKED`, only the checkout, never its cart. The database's clock decides.
- `CHECKOUT_JOB_ENABLED=false` is for an emergency only. It is not the switch of the checkout: a checkout that was started must end.
- At shutdown the running question is the last one and its answer still counts: `await-termination-period` (22 s) is longer than one can take (21 s). Change them together.

## Calls to other services
`POST /internal/v1/store/cart-items` of stores-service (an add, the page and the checkout) and `POST /internal/v1/inventory/availability` of inventory-service (the page and the checkout),
by `ServicesFacts` through `InternalCalls` (`infrastructure/client`); `by-key/expire` of order-service by `OrderCheckouts`, only for the job above, through the same `InternalCalls`:
- **One time limit for the token and the calls together**: an add 1.5 s, the page and the checkout 2 s with at most 1.5 s per call. Measured to the last byte of the
  body. No retry: the contract says so, and the customer is waiting. On a timeout cancel the future that `sendAsync` returned, never one derived from it.
- The page sends both calls before it waits for the first. Close every `Call`: that ends one nobody waits for.
- At most 16 calls at once **per service**, without waiting. A place is given back when its own call ends, not when the page is done, so a service that
  hangs never uses up the places of the other.
- **No answer means unknown**, never "not found": an add gets 503 `STORE_UNAVAILABLE`, and nothing is written. A store or item
  that is missing in the answer, or lacks a field it always has, is left out and counted (INCOMPLETE_ANSWER). An item without a price cannot
  be added either.
- The service token comes from oms-core's `ServiceTokenClient`. `call-timeout` must stay below the 1.5 s, or a slow Keycloak never
  starts the 5 s pause.
- Logs: the reason and the status only.

Port **8108**; actuator on the management port **9108**. It reads two Kafka topics and sends `PlaceCheckout` (above); no `/internal` endpoint of its own.

## Security
- oms-core's `OmsSecurity` (`infrastructure/security/SecurityConfig`, `oms.security` in `application.yaml`): `/v1` and
  `/internal` ENFORCE, no anonymous path, every other path denied. API docs only with `public-docs` (localdev).
- **Who:** `@CurrentCustomer CustomerId`, always the **first** handler parameter: arguments are resolved in order, so a `sub` that
  is not a UUID is 403 before the body is read.
- Actuator health and metrics only on the management port, not authenticated: keep 9108 off the public network.
  `ManagementPortRequestMatcher` compares the request's **socket** port, never a header. Exposing another endpoint needs
  both `application.yaml` and `SecurityConfig`.
- `RequestGuardFilter` runs before security on `/v1/**`: `Cache-Control: no-store` on every answer; a POST or PUT that is not
  JSON → 415; a body over 4 KB (16 KB for exactly `/v1/cart/me/checkout`, which has an address) → 413, also a chunked one. A DELETE needs no content type. It matches the decoded path. Spring's
  `FormContentFilter` is off: it would read a form body of any size before the token is checked.

## Logs
What a customer buys, order numbers, addresses, the notes and the token appear in no log line, exception message or metric.
- oms-core's request log stays off (`app.logging.http.enabled: false`); `AccessLogFilter` writes one line per request: method,
  path, status, duration.
- The loggers pinned at INFO in `application.yaml` print bodies, bound values or headers below INFO: **never lower one**
  (`ApplicationConfigTest`).
- `CartExceptionHandler` replaces oms-core's handler (left out of the component scan): fixed texts, one line for a refused
  request, and a 5xx logs class names, SQL states and stack frames only (`Redacted`). **oms-core's own exceptions (`NotFoundException`,
  `ValidationException`, `BusinessException`) still answer and log their message:** do not use them here; a refusal is a `Refusal`. A handler that fails itself sends the original exception to the
  log: keep handlers trivial, and keep `JsonOnlyConfig` (every answer is JSON, whatever `Accept` asks for).
- **Spring logs one exception with its message:** the one that a failing rollback replaces ("Application exception overridden by rollback
  exception", ERROR). So no exception thrown inside a transaction names a SKU, a product or anything of the body.
- `logServerErrorDetail=false` on every connection to this database, or Postgres's "Failing row contains (…)" ends up in an
  exception message. Flyway uses the application DataSource for that reason: never give it its own url.

## Database busy
`DatabaseFailures`, by SQL state: a lock, statement or transaction timeout, no connection (3 s), or a lost connection → 503
`CART_BUSY` + `Retry-After: 1`. Other database failures are a 500. A pooled connection is checked for 2 s at most before it is given out (`validation-timeout`). `socketTimeout` (15 s) ends a statement on a dead connection. **When a
connection dies inside a transaction, the rollback fails too and its exception, without a SQL state, replaces the first one**: that
is busy as well (`BrokenConnectionIT` freezes the database to prove it). `isServerFailure`, for the listeners, leaves the timeouts out and
counts a full disk, no memory and I/O errors too.

## Layout (`com.dotran.oms.cart`)

```
CartServiceApplication        scans com.dotran.oms, minus oms-core's cloud package and its GlobalExceptionHandler
domain/model                  Delivery, CheckoutKey, CheckoutOutcome with PlacedOrder and RejectionReason; Cart, CartStatus, CartLine, Item, ItemSnapshot, Quantity, SkuCode, Note, NoteChange, PricesDigest, Texts, CartChange; CartPage from CartFacts, with StoreFlag, LineFlag, CurrencyRules (no Spring)
domain/exception              CartRefusedException + Refusal, InvalidFieldException
application/usecase, service  one use case per call; CartTransactions, ExpectedUser, CheckoutSwitch
application/event             PlaceCheckout (the name of the command; the workspace's facts are read from it)
application/repository        CartRepository, AddKeyRepository, CheckoutRepository, HousekeepingRepository
application/client            StoreFactsClient (an add), CartFactsClient (the page, the checkout), OrderCheckoutsClient (the job)
infrastructure/persistence    the adapters (JdbcTemplate), DatabaseFailures
infrastructure/client         ClientsConfig, ServicesFacts, OrderCheckouts, InternalCalls, the three services' messages
infrastructure/checkout       CheckoutOutcomeReader (JSON → domain), CheckoutOutcomes (applies, counts, logs)
infrastructure/message        CheckoutReplyConsumers, CheckoutReplyMessage, KafkaMdc
infrastructure/rest           api, dto, mapper, exception
infrastructure/metrics        CartMetrics
infrastructure/scheduling     HousekeepingJob, CheckoutJob, OldestOverdueGauge, OldestCheckoutGauge; a thread for each job and one for the gauges
infrastructure/logging        Redacted
infrastructure/security       SecurityConfig, CurrentCustomer and its resolver, CustomerIds, ManagementPortRequestMatcher, denial metrics
infrastructure/config         JacksonConfig (a number or boolean is never taken as text), JsonOnlyConfig, CheckoutConfig (the switch), MessagingConfig (decoder, dead-letter topics), KafkaErrorHandlingConfig
infrastructure/web            RequestGuardFilter, AccessLogFilter
```

Persistence is plain JDBC; oms-core's JPA starter is excluded in `build.gradle`. No Bean Validation: the domain checks the values.
The classes under `security`, `web`, `config`, `Redacted`, `DatabaseFailures` and most of `CartExceptionHandler` are copies of customer-service's, adapted: a fix in one belongs in
both. Move them to oms-core when a third service needs them. `KafkaMdc` and `KafkaErrorHandlingConfig` come from order-service.

## Metrics and alerts
Besides Spring Boot's own; never an id in a tag:

| Metric | Counts |
|---|---|
| `cart.add{result}` | adds: ADDED (a repeat too), or the code of the refusal; not the ones a busy database ended (`cart.busy`) |
| `cart.conflict{reason}` | every 409, by code |
| `cart.busy` | 503 `CART_BUSY` |
| `cart.closed{by}` | overdue carts closed: CALL (a customer came back), JOB |
| `cart.job.failures{step}` | failed steps of the housekeeping, and SEND_AGAIN and ASK of the checkout job; not a question without an answer (`cart.facts.unknown`) |
| `cart.overdue.oldest.seconds` | gauge, read once a minute: how long the oldest overdue cart waits for the job; NaN when unknown |
| `cart.checkout.oldest.seconds` | gauge, read once a minute, also with the job off: age of the oldest open checkout, 0 without one; a locked cart without an open checkout counts from its last activity |
| `cart.checkout.requests{result}` | answers to POST checkout: STARTED, REPEATED, or the code of the refusal; not a 400, and not the ones a busy database ended (`cart.busy`) |
| `cart.checkout.outcomes{result,via}` | outcomes read: PLACED, REJECTED, DUPLICATE, CONTRADICTION, UNKNOWN, CONTENT_MISMATCH; via REPLY (a message) or ASKED (the job) |
| `cart.checkout.unknown.reasons{what}` | in applied refusals: CODE (unknown, kept), DETAIL (not readable, left out) |
| `cart.dead.letters{topic}` | records sent to `<topic>.DLT` |
| `cart.facts.unknown{source,reason}` | calls to `stores`, `inventory` or `order` without a usable answer: NO_TOKEN, TOO_MANY_CALLS, NO_ANSWER_IN_TIME, NOT_REACHABLE, REFUSED (401, 403), FAILED, UNREADABLE_ANSWER, INCOMPLETE_ANSWER, INTERRUPTED |
| `cart.service.token.failures{reason}` | failed fetches of the service token |
| `cart.security.denied{reason}` | MISSING_TOKEN, INVALID_TOKEN, FORBIDDEN, KEYS_UNAVAILABLE |
| `security.jwks.fetch.failures` | gauge: failed fetches of the signing keys in a row |

Alerts to define with the alert backend (open question 70 in oms-workspace): `security.jwks.fetch.failures` > 0 for 2 min; any
KEYS_UNAVAILABLE; a spike of INVALID_TOKEN; any REFUSED of `cart.facts.unknown` or `cart.service.token.failures` (a wrong setting, needs
a person); the other `cart.facts.unknown`, `cart.add{STORE_UNAVAILABLE}`, `cart.checkout.requests{PRICE_UNKNOWN}` and `cart.busy` rising; `cart.overdue.oldest.seconds` > 1 hour, or NaN for 10 min; `cart.job.failures` rising; `cart.checkout.oldest.seconds` > 15 min, or NaN for 10 min; any CONTRADICTION or CONTENT_MISMATCH of `cart.checkout.outcomes`; any `cart.dead.letters` (the cart stays locked until the job asks); 5xx answers rising; `hikaricp.connections.pending` > 0 for 1 min.

## Tests
- `./gradlew test`: no Docker. `ApplicationConfigTest` pins the committed settings, `SecuritySliceTest` the chains and
  `ErrorAnswersSliceTest` the shared error answers, because the integration job is not a required check. `CartTest`, `CartPageTest` and `PricesDigestTest` the rules, `InternalCallsTest` the calls against a real HTTP server, `CheckoutReplyConsumersTest` the replies against copies of the contracts (`src/test/resources/contracts`),
  `CartControllerSliceTest` and `CheckoutControllerSliceTest` the contract's answers and their order, `DeliveryTest` order-service's limits, `CheckoutConfigTest` the switch.
- `./gradlew integrationTest` (Docker): `support/PostgresIT` starts the whole application on random ports with one Postgres 16
  container, `TokenIssuer`, which signs real tokens as Keycloak would, and `OtherServices`, a stand-in for the three services. The jobs are off there; `HousekeepingIT` calls the steps, and checks the indexes with Postgres's own counters. `CartLinesIT` (the
  contract end to end, two customers, the 7 days), `CartPageIT`, `CartRaceIT` (the races of `flows/cart.md`, the other side held open),
  `ConnectionUseIT`, `LogSecrecyIT` (root at TRACE). `CartTablesIT` (V1 and V2, the constraints by name), `CheckoutMigrationIT` (V2 on existing carts, with V1's statements), `OneOpenCartIT`,
  `CheckoutOutcomeIT` (each outcome with its races), `CheckoutFollowUpIT` (the times, the command against its contract, each answer of order-service). `support/KafkaIT` adds a real Kafka (`apache/kafka-native`) and switches the listeners on, which are off elsewhere: `CheckoutRepliesIT`,
  `ReplyLogSecrecyIT`; `WithoutKafkaIT` starts without a broker. `support/CheckoutIT` also switches new checkouts on, which needs the job on (its first run comes after an hour): `StartCheckoutIT`,
  `StartCheckoutRaceIT` (the other press held open, also between the two reads), `CheckoutLogSecrecyIT`; `CheckoutOffIT` has the committed default.
  `ClosedServiceIT` (what each port answers without and with a real token, the guard on real requests), `BrokenConnectionIT`. Random ports are a
  stated exception to sa-testing-strategy rule 8: MockMvc cannot show two ports.

## Git workflow

Branch **from `develop`** (`feature/…`, `fix/…`), PR **into `develop`**. Never push to `master` or `develop`.

## Build & run
- Locally `../oms-core` is used as a composite build and `coreVersion` is ignored; CI uses `coreVersion` from GitHub
  Packages (ADR 0005). Never merge an `-rc` pin (`core-pin` check).
- `SPRING_PROFILES_ACTIVE=localdev ./gradlew bootRun`: the local Postgres (database `cart`), Kafka and Keycloak of the
  `development` repo; Swagger at `http://localhost:8108/swagger-ui.html`, health at `http://localhost:9108/actuator/health`.
- In Docker: `Dockerfile` copies the jar that `./gradlew bootJar` built; `development`'s `docker/apps.sh up` builds and starts it with the other services
  (its `docs/local-apps.md`). A setting with a `localhost` default needs its container address in that repo's `docker-compose.apps.yml`.
- Elsewhere `OMS_SECURITY_ISSUER_URI` and `OMS_SECURITY_JWK_SET_URI` are required (no default), and `DB_URL` (with
  `currentSchema=cart`), `DB_USER`, `DB_PASSWORD`,
  `STORES_SERVICE_URL`, `INVENTORY_SERVICE_URL`, `ORDER_SERVICE_URL`, `OMS_SERVICE_TOKEN_URI`, `CART_SERVICE_CLIENT_SECRET`. A missing one stops the start and is named.
  **Not so `KAFKA_BOOTSTRAP_SERVERS`**: without it the service looks for Kafka on `localhost:9092`, seems healthy and hears no answer. `KAFKA_DLT_REPLICAS` (1) is 3 in production.

## Pitfalls
- Do not add `spring.profiles.include: core`: oms-core's `application-core.yaml` turns the API docs on and sets AWS
  client values.
- Never edit an applied migration; the next one is `V3__….sql`.
- Health includes the database: with it down the answer (503) takes up to 3 s (the pool's wait). Never restart on it.
