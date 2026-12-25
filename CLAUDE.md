# cart-service — Cart bounded context

Part of the OMS. System-wide map, rules and other services: **`oms-workspace`** (https://github.com/domt97/oms-workspace
— `CLAUDE.md`, `architecture/`). The design of this service is ADR 0011; its rules are BR-CRT-01..07 and BR-USR-02; its flow
and races are `architecture/flows/cart.md`; its contract is `architecture/integration.md`, *REST — cart-service*. How much
review a change gets: workspace `CLAUDE.md` → *Review policy*. Branches, CI and oms-core releases: workspace
`architecture/delivery.md`.

**State:** the cart can be changed and counted. Not built yet: the cart page (`GET /v1/cart/me`), the call to inventory-service, and the
jobs that close overdue carts and delete old rows.

## Owns

The server cart: at most one live cart per customer, with items of several stores. Postgres DB `cart`, schema `cart` (V1):

| Table | Holds |
|---|---|
| `carts` | customer, status (`ACTIVE`, `ABANDONED`), `version` (+ 1 with every change of the lines), last activity, closing time |
| `cart_lines` | one row per item (store + SKU) with quantity 1–99, and the names, photo and price of the time it was added |
| `cart_add_keys` | the `Idempotency-Key` of each successful add with its content, kept 24 hours |

- `customer_id` is the `sub` of the customer's token (`CustomerId`). Customer-owned data: **no merchant owns a cart**; the
  `merchant_id` of a line only names the store's merchant. A request reads and writes by `customer_id`, or by the id of a cart it read that way; only the
  housekeeping jobs (not built yet) will work across customers.
- **One live cart per customer** is `uk_carts_live` (partial unique index), never a check in code.
- **`closed_at` = `last_activity_at` + 168 hours**, whoever closes the cart. Hours, not `'7 days'`: that would shift with a clock
  change of the session's time zone.

## Changing the cart
`/v1/cart/me`: `GET /summary`, `POST /lines`, `PUT` and `DELETE /lines/{lineId}`, `POST /clear`. `domain/model/Cart` decides (99 per line, 100
lines, 10 stores, whether anything changed); the services only load, call it and save.

- **Transactions** (`CartTransactions`: READ COMMITTED, 5 s), not `@Transactional`: an add asks stores-service between two of them and
  holds no connection meanwhile (`ConnectionUseIT`).
- **`CartRepository.lockLive`** is the first step of every write: it locks the live cart, or closes it when it is overdue. A refusal
  must then be thrown **after** the commit, or the cart is open again (`SetQuantityService`). The lines are read in a second
  statement, after the lock.
- **The database's clock decides** (`now()`): overdue is `last_activity_at <= now() - 168 hours`, everywhere the same.
- **Only a real change** raises the version and renews the 7 days. `CartRepository.save` refuses a cart that was not locked.
- **An add** (`AddLineService`): key → stores-service → limits. The key is taken in the transaction that writes the line, so a refused add
  leaves it free. A lost race (another first add, a key or cart that vanished) rolls back and runs once more, then `CART_BUSY`.
- **Lock order:** the key, then the cart. Every other write locks only the cart.
- A code that has moved to another product: the line takes the new product and only the added quantity (a safety net; BR-CAT-09
  prevents it today).
- **Refusals** are `CartRefusedException(Refusal)`; the enum names are the API's codes (renaming one is BREAKING), and
  `CartExceptionHandler` gives each its status and text.
- **Numbers in bodies** are `JsonNode`s: Jackson would turn 1.5 into 1. `CartRestMapper` reports all wrong values at once.

## Calls to other services
`POST /internal/v1/store/cart-items` of stores-service, through `infrastructure/client/InternalCalls`:
- **One time limit for the token and the call together** (an add: 1.5 s), measured to the last byte of the body. No retry: the contract
  says so, and the customer is waiting. On a timeout cancel the future that `sendAsync` returned, never one derived from it.
- At most 16 calls at once per service, without waiting.
- **No answer means unknown**, never "not found": an add gets 503 `STORE_UNAVAILABLE`, and nothing is written. A store or item
  that is missing in the answer, or lacks a field it always has, is left out and counted (INCOMPLETE_ANSWER). An item without a price cannot
  be added either.
- The service token comes from oms-core's `ServiceTokenClient`. `call-timeout` must stay below the 1.5 s, or a slow Keycloak never
  starts the 5 s pause.
- Logs: the reason and the status only.

Port **8108**; actuator on the management port **9108**. No events, no Kafka, no outbox, no `/internal` endpoint of its own. The real checkout
comes with ADR 0011, part B.

## Security
- oms-core's `OmsSecurity` (`infrastructure/security/SecurityConfig`, `oms.security` in `application.yaml`): `/v1` and
  `/internal` ENFORCE, no anonymous path, every other path denied. API docs only with `public-docs` (localdev).
- **Who:** `@CurrentCustomer CustomerId`, always the **first** handler parameter: arguments are resolved in order, so a `sub` that
  is not a UUID is 403 before the body is read.
- Actuator health and metrics only on the management port, not authenticated: keep 9108 off the public network.
  `ManagementPortRequestMatcher` compares the request's **socket** port, never a header. Exposing another endpoint needs
  both `application.yaml` and `SecurityConfig`.
- `RequestGuardFilter` runs before security on `/v1/**`: `Cache-Control: no-store` on every answer; a POST or PUT that is not
  JSON → 415; a body over 4 KB → 413, also a chunked one. A DELETE needs no content type. It matches the decoded path. Spring's
  `FormContentFilter` is off: it would read a form body of any size before the token is checked.

## Logs
What a customer buys and the token appear in no log line, exception message or metric.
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
is busy as well (`BrokenConnectionIT` freezes the database to prove it).

## Layout (`com.dotran.oms.cart`)

```
CartServiceApplication        scans com.dotran.oms, minus oms-core's cloud package and its GlobalExceptionHandler
domain/model                  Cart, CartLine, Item, ItemSnapshot, Quantity, SkuCode, Texts, CartChange (no Spring)
domain/exception              CartRefusedException + Refusal, InvalidFieldException
application/usecase, service  one use case per call; CartTransactions, ExpectedUser
application/repository        CartRepository, AddKeyRepository
application/client            StoreFactsClient
infrastructure/persistence    the two adapters (JdbcTemplate), DatabaseFailures
infrastructure/client         ClientsConfig, InternalCalls, StoresCartItemsClient
infrastructure/rest           api, dto, mapper, exception
infrastructure/metrics        CartMetrics
infrastructure/security       SecurityConfig, CurrentCustomer and its resolver, CustomerIds, ManagementPortRequestMatcher, denial metrics
infrastructure/config         JacksonConfig (a number or boolean is never taken as text), JsonOnlyConfig
infrastructure/web            RequestGuardFilter, AccessLogFilter
```

Persistence is plain JDBC; oms-core's JPA starter is excluded in `build.gradle`. No Bean Validation: the domain checks the values.
The classes under `security`, `web`, `config`, `Redacted`, `DatabaseFailures` and most of `CartExceptionHandler` are copies of customer-service's, adapted: a fix in one belongs in
both. Move them to oms-core when a third service needs them.

## Metrics and alerts
Besides Spring Boot's own; never an id in a tag:

| Metric | Counts |
|---|---|
| `cart.add{result}` | adds: ADDED (a repeat too), or the code of the refusal; not the ones a busy database ended (`cart.busy`) |
| `cart.conflict{reason}` | every 409, by code |
| `cart.busy` | 503 `CART_BUSY` |
| `cart.closed{by}` | overdue carts closed: CALL |
| `cart.facts.unknown{source,reason}` | calls to `stores` without a usable answer: NO_TOKEN, TOO_MANY_CALLS, NO_ANSWER_IN_TIME, NOT_REACHABLE, REFUSED (401, 403), FAILED, UNREADABLE_ANSWER, INCOMPLETE_ANSWER, INTERRUPTED |
| `cart.service.token.failures{reason}` | failed fetches of the service token |
| `cart.security.denied{reason}` | MISSING_TOKEN, INVALID_TOKEN, FORBIDDEN, KEYS_UNAVAILABLE |
| `security.jwks.fetch.failures` | gauge: failed fetches of the signing keys in a row |

Alerts to define with the alert backend (open question 70 in oms-workspace): `security.jwks.fetch.failures` > 0 for 2 min; any
KEYS_UNAVAILABLE; a spike of INVALID_TOKEN; any REFUSED of `cart.facts.unknown` or `cart.service.token.failures` (a wrong setting, needs
a person); the other `cart.facts.unknown`, `cart.add{STORE_UNAVAILABLE}` and `cart.busy` rising; 5xx answers rising; `hikaricp.connections.pending` > 0 for 1 min.

## Tests
- `./gradlew test`: no Docker. `ApplicationConfigTest` pins the committed settings, `SecuritySliceTest` the chains and
  `ErrorAnswersSliceTest` the shared error answers, because the integration job is not a required check. `CartTest` the rules, `InternalCallsTest` the call against a real HTTP server,
  `CartControllerSliceTest` the contract's answers and their order.
- `./gradlew integrationTest` (Docker): `support/PostgresIT` starts the whole application on random ports with one Postgres 16
  container, `TokenIssuer`, which signs real tokens as Keycloak would, and `OtherServices`, a stand-in for stores-service. `CartLinesIT` (the
  contract end to end, two customers, the 7 days), `CartRaceIT` (the races of `flows/cart.md`, the other side held open),
  `ConnectionUseIT`, `LogSecrecyIT` (root at TRACE). `CartTablesIT` (V1, the constraints by name),
  `ClosedServiceIT` (what each port answers without and with a real token, the guard on real requests), `BrokenConnectionIT`. Random ports are a
  stated exception to sa-testing-strategy rule 8: MockMvc cannot show two ports.

## Git workflow

Branch **from `develop`** (`feature/…`, `fix/…`), PR **into `develop`**. Never push to `master` or `develop`.

## Build & run
- Locally `../oms-core` is used as a composite build and `coreVersion` is ignored; CI uses `coreVersion` from GitHub
  Packages (ADR 0005). Never merge an `-rc` pin (`core-pin` check).
- `SPRING_PROFILES_ACTIVE=localdev ./gradlew bootRun`: the local Postgres (database `cart`) and Keycloak of the
  `development` repo; Swagger at `http://localhost:8108/swagger-ui.html`, health at `http://localhost:9108/actuator/health`.
- Elsewhere `OMS_SECURITY_ISSUER_URI` and `OMS_SECURITY_JWK_SET_URI` are required (no default), and `DB_URL` (with
  `currentSchema=cart`), `DB_USER`, `DB_PASSWORD`,
  `STORES_SERVICE_URL`, `OMS_SERVICE_TOKEN_URI`, `CART_SERVICE_CLIENT_SECRET`. A missing one stops the start and is named.

## Pitfalls
- Do not add `spring.profiles.include: core`: oms-core's `application-core.yaml` turns the API docs on and sets AWS
  client values.
- Never edit an applied migration; the next one is `V2__….sql`.
- Health includes the database: with it down the answer (503) takes up to 3 s (the pool's wait). Never restart on it.
