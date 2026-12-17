CREATE TABLE customer_order_notice (
    client_id bigint NOT NULL REFERENCES client (id) ON DELETE CASCADE,
    event_id uuid NOT NULL,
    order_id bigint NOT NULL REFERENCES orders (id) ON DELETE CASCADE,
    state varchar(20) NOT NULL CHECK (state IN (
        'PENDING', 'IN_KITCHEN', 'READY', 'ON_DELIVERY', 'DELIVERED', 'CANCELLED', 'NOT_DELIVERED'
    )),
    occurred_at timestamptz NOT NULL,
    PRIMARY KEY (client_id, event_id)
);

CREATE INDEX customer_order_notice_page_idx ON customer_order_notice (client_id, occurred_at DESC, event_id DESC);
CREATE INDEX customer_order_notice_order_idx ON customer_order_notice (order_id);
