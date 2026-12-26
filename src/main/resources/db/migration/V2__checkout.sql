-- Prepares the cart for the real checkout (ADR 0011, part B; BR-CRT-04, 08, 09). Nothing writes the new statuses, cart_checkouts
-- or outbox_events yet.
-- Expand step: an instance of the version before this one goes on working on these tables, and it can be rolled back to.
-- carts first, then cart_lines, as every request locks them. Cart calls wait meanwhile.

-- Fail fast instead of queueing behind a running transaction and blocking every cart call.
SET LOCAL lock_timeout = '5s';

ALTER TABLE carts
    DROP CONSTRAINT ck_carts_status,
    DROP CONSTRAINT ck_carts_closed,
    ADD CONSTRAINT ck_carts_status CHECK (status IN ('ACTIVE', 'CHECKING_OUT', 'CHECKED_OUT', 'ABANDONED')),
    ADD CONSTRAINT ck_carts_closed CHECK ((status IN ('ABANDONED', 'CHECKED_OUT')) = (closed_at IS NOT NULL));

COMMENT ON COLUMN carts.closed_at IS
    'ABANDONED: last_activity_at + 168 hours (BR-CRT-05). CHECKED_OUT: when the final outcome of the checkout was applied.';

-- One cart per customer that is live or being ordered: no second cart starts meanwhile (BR-CRT-01, 04).
-- uk_carts_live stays for the version before this one; it is dropped in a later migration.
CREATE UNIQUE INDEX uk_carts_open ON carts (customer_id) WHERE status IN ('ACTIVE', 'CHECKING_OUT');

DROP INDEX ix_carts_newest_closed;
CREATE INDEX ix_carts_newest_closed ON carts (customer_id, closed_at DESC) WHERE status IN ('ABANDONED', 'CHECKED_OUT');
DROP INDEX ix_carts_closed;
CREATE INDEX ix_carts_closed ON carts (closed_at) WHERE status IN ('ABANDONED', 'CHECKED_OUT');

-- The shopper's note on an item (BR-CRT-09). The length counts code points. Free text, may hold personal data: never logged.
ALTER TABLE cart_lines
    ADD COLUMN note VARCHAR(100),
    ADD CONSTRAINT ck_cart_lines_note CHECK (note <> '');

-- One row per checkout, under its key: cart id + version (BR-ORD-05). A rejected cart opens again with a higher version, so its next
-- checkout is another row.
CREATE TABLE cart_checkouts
(
    cart_id        UUID        NOT NULL,
    cart_version   BIGINT      NOT NULL,
    customer_id    UUID        NOT NULL,
    status         VARCHAR(20) NOT NULL,
    -- What PlaceCheckout says, to send it again unchanged. It holds the address, so it goes with the final outcome.
    content        JSONB,
    -- requestedAt of the command: the first send. Every later one repeats this value.
    requested_at   TIMESTAMPTZ NOT NULL,
    attempts       INTEGER     NOT NULL DEFAULT 0,
    next_action_at TIMESTAMPTZ,
    checkout_id    UUID,
    -- PLACED: as in CheckoutPlaced. REJECTED: the reasons of CheckoutRejected; STALE and EXPIRED are reasons too.
    orders         JSONB,
    reasons        JSONB,
    decided_at     TIMESTAMPTZ,
    CONSTRAINT pk_cart_checkouts PRIMARY KEY (cart_id, cart_version),
    CONSTRAINT fk_cart_checkouts_cart FOREIGN KEY (cart_id) REFERENCES carts (id) ON DELETE CASCADE,
    CONSTRAINT ck_cart_checkouts_status CHECK (status IN ('PLACING', 'PLACED', 'REJECTED')),
    CONSTRAINT ck_cart_checkouts_version CHECK (cart_version >= 0),
    CONSTRAINT ck_cart_checkouts_attempts CHECK (attempts >= 0),
    -- jsonb_typeof: a JSON null is not a SQL NULL.
    CONSTRAINT ck_cart_checkouts_content CHECK ((status = 'PLACING') = (content IS NOT NULL) AND jsonb_typeof(content) = 'object'),
    CONSTRAINT ck_cart_checkouts_next_action CHECK ((status = 'PLACING') = (next_action_at IS NOT NULL)),
    CONSTRAINT ck_cart_checkouts_decided CHECK ((status = 'PLACING') = (decided_at IS NULL)
        AND (status = 'PLACING') = (checkout_id IS NULL)),
    CONSTRAINT ck_cart_checkouts_orders CHECK ((status = 'PLACED') = (orders IS NOT NULL) AND jsonb_typeof(orders) = 'array'),
    CONSTRAINT ck_cart_checkouts_reasons CHECK ((status = 'REJECTED') = (reasons IS NOT NULL) AND jsonb_typeof(reasons) = 'array')
);

-- A cart is ordered once at a time.
CREATE UNIQUE INDEX uk_cart_checkouts_placing ON cart_checkouts (cart_id) WHERE status = 'PLACING';
-- The job that sends again and expires.
CREATE INDEX ix_cart_checkouts_due ON cart_checkouts (next_action_at) WHERE status = 'PLACING';
-- A customer's newest checkout.
CREATE INDEX ix_cart_checkouts_newest ON cart_checkouts (customer_id, requested_at DESC);
-- The job that deletes decided checkouts after 30 days.
CREATE INDEX ix_cart_checkouts_decided ON cart_checkouts (decided_at) WHERE status <> 'PLACING';

-- Transactional outbox (workspace system rules 2 and 8, ADR 0007). Debezium will publish every INSERT to the topic named by
-- event_type, key aggregate_id, payload as the value and correlation_context as a header. Rows are inserted and deleted in the same
-- transaction, so the table stays empty: no status column, no index. id = the payload's eventId.
-- customer_id: whatever this service sends belongs to a customer (system rule 4).
CREATE TABLE outbox_events
(
    id                  UUID         NOT NULL PRIMARY KEY,
    customer_id         UUID         NOT NULL,
    aggregate_type      VARCHAR(50)  NOT NULL,
    aggregate_id        UUID         NOT NULL,
    event_type          VARCHAR(100) NOT NULL,
    payload             JSONB        NOT NULL,
    correlation_context JSONB        NOT NULL DEFAULT '{}',
    created_at          TIMESTAMPTZ  NOT NULL
);
