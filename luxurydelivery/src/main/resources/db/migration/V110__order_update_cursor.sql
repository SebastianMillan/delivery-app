CREATE TABLE order_update_cursor (
    restaurant_id bigint PRIMARY KEY REFERENCES restaurant (id) ON DELETE CASCADE,
    cursor_id uuid NOT NULL
);
