CREATE TABLE checkout_quote (
    id uuid PRIMARY KEY,
    client_id bigint NOT NULL REFERENCES client (id),
    cart_revision uuid NOT NULL,
    restaurant_id bigint NOT NULL REFERENCES restaurant (id),
    expires_at timestamptz NOT NULL,
    starts_at timestamptz NOT NULL,
    ends_at timestamptz NOT NULL CHECK (ends_at >= starts_at),
    snapshot jsonb NOT NULL,
    UNIQUE (id, client_id, cart_revision)
);

CREATE TABLE checkout_attempt (
    id uuid PRIMARY KEY,
    client_id bigint NOT NULL,
    quote_id uuid NOT NULL,
    cart_revision uuid NOT NULL,
    idempotency_key uuid NOT NULL,
    fingerprint varchar(64) NOT NULL,
    pay_by timestamptz NOT NULL,
    status varchar(24) NOT NULL,
    refund_status varchar(24) NOT NULL,
    order_id bigint UNIQUE REFERENCES orders (id),
    FOREIGN KEY (quote_id, client_id, cart_revision) REFERENCES checkout_quote (id, client_id, cart_revision),
    UNIQUE (client_id, idempotency_key),
    CHECK (
        (status IN ('PENDING_PAYMENT', 'EXPIRED', 'FAILED') AND order_id IS NULL AND refund_status = 'NONE')
        OR (status = 'COMPLETED' AND order_id IS NOT NULL
            AND refund_status IN ('NONE', 'REFUND_PENDING', 'REFUNDED', 'REFUND_FAILED'))
        OR (status = 'CLOSED_UNFULFILLED' AND order_id IS NULL
            AND refund_status IN ('REFUND_PENDING', 'REFUNDED', 'REFUND_FAILED'))
    )
);

CREATE UNIQUE INDEX checkout_one_chargeable_revision
    ON checkout_attempt (client_id, cart_revision)
    WHERE status IN ('PENDING_PAYMENT', 'COMPLETED', 'CLOSED_UNFULFILLED');
