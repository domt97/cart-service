-- The server cart (ADR 0011, BR-CRT-01..07). Customer-owned data: no merchant owns a cart (system rule 4). A request
-- reads and writes by customer_id, the `sub` of the customer's token, or by the id of a cart it read that way.
CREATE TABLE carts
(
    id               UUID PRIMARY KEY,
    customer_id      UUID        NOT NULL,
    status           VARCHAR(20) NOT NULL,
    -- Rises with every change of the lines; cart id + version is the checkout key (BR-ORD-05).
    version          BIGINT      NOT NULL,
    last_activity_at TIMESTAMPTZ NOT NULL,
    created_at       TIMESTAMPTZ NOT NULL,
    -- last_activity_at + 168 hours (BR-CRT-05), whoever closes the cart and whenever.
    closed_at        TIMESTAMPTZ,
    CONSTRAINT ck_carts_status CHECK (status IN ('ACTIVE', 'ABANDONED')),
    CONSTRAINT ck_carts_version CHECK (version >= 0),
    CONSTRAINT ck_carts_closed CHECK ((status = 'ABANDONED') = (closed_at IS NOT NULL))
);

-- One live cart per customer (BR-CRT-01).
CREATE UNIQUE INDEX uk_carts_live ON carts (customer_id) WHERE status = 'ACTIVE';
-- The job that closes overdue carts.
CREATE INDEX ix_carts_activity ON carts (last_activity_at) WHERE status = 'ACTIVE';
-- A customer's newest closed cart, for the message after 7 days.
CREATE INDEX ix_carts_newest_closed ON carts (customer_id, closed_at DESC) WHERE status = 'ABANDONED';
-- The job that deletes closed carts after 30 days.
CREATE INDEX ix_carts_closed ON carts (closed_at) WHERE status = 'ABANDONED';

CREATE TABLE cart_lines
(
    id            UUID PRIMARY KEY,
    cart_id       UUID           NOT NULL,
    merchant_id   UUID           NOT NULL,
    store_id      UUID           NOT NULL,
    product_id    UUID           NOT NULL,
    sku           VARCHAR(100)   NOT NULL,
    quantity      SMALLINT       NOT NULL,
    -- As they were when the item was last added: the price to flag a change, the rest for an item without current facts
    -- or no longer on sale.
    store_name    VARCHAR(255)   NOT NULL,
    product_name  VARCHAR(255)   NOT NULL,
    sku_name      VARCHAR(255),
    thumbnail_url TEXT,
    price         NUMERIC(18, 2) NOT NULL,
    currency      VARCHAR(3)     NOT NULL,
    added_at      TIMESTAMPTZ    NOT NULL,
    updated_at    TIMESTAMPTZ    NOT NULL,
    CONSTRAINT fk_cart_lines_cart FOREIGN KEY (cart_id) REFERENCES carts (id) ON DELETE CASCADE,
    -- One line per item (BR-CRT-02); also the index for reading a cart's lines.
    CONSTRAINT uk_cart_lines_item UNIQUE (cart_id, store_id, sku),
    CONSTRAINT ck_cart_lines_quantity CHECK (quantity BETWEEN 1 AND 99),
    CONSTRAINT ck_cart_lines_price CHECK (price >= 0)
);

-- One row per successful add, kept 24 hours, so that a repeated add counts once. The content tells a repeat from a reused key.
CREATE TABLE cart_add_keys
(
    customer_id     UUID         NOT NULL,
    idempotency_key UUID         NOT NULL,
    merchant_id     UUID         NOT NULL,
    store_id        UUID         NOT NULL,
    product_id      UUID         NOT NULL,
    sku             VARCHAR(100) NOT NULL,
    quantity        SMALLINT     NOT NULL,
    created_at      TIMESTAMPTZ  NOT NULL,
    CONSTRAINT pk_cart_add_keys PRIMARY KEY (customer_id, idempotency_key)
);

CREATE INDEX ix_cart_add_keys_created ON cart_add_keys (created_at);
