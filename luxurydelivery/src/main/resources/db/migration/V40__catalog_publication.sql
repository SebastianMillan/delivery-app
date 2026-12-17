ALTER TABLE product ADD COLUMN menu_status varchar(16) NOT NULL DEFAULT 'PUBLISHED'
    CHECK (menu_status IN ('DRAFT', 'PUBLISHED', 'PAUSED', 'SOLD_OUT'));

CREATE TABLE catalog_audit (
    id uuid PRIMARY KEY,
    actor_id bigint NOT NULL,
    restaurant_id bigint NOT NULL,
    product_id bigint,
    action varchar(32) NOT NULL,
    previous_status varchar(16),
    new_status varchar(16),
    occurred_at timestamp(6) with time zone NOT NULL
);

CREATE INDEX catalog_audit_restaurant_time_idx ON catalog_audit (restaurant_id, occurred_at);
