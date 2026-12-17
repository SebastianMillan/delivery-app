CREATE TABLE order_event_outbox (
    event_id uuid PRIMARY KEY,
    aggregate_id text NOT NULL,
    event_sequence bigint NOT NULL CHECK (event_sequence > 0),
    envelope jsonb NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    available_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    lease_token uuid,
    published_at timestamptz,
    UNIQUE (aggregate_id, event_sequence)
);

CREATE INDEX order_event_outbox_pending_by_aggregate
    ON order_event_outbox (aggregate_id, event_sequence) WHERE published_at IS NULL;

CREATE INDEX order_event_outbox_pending_by_availability
    ON order_event_outbox (available_at, event_id) WHERE published_at IS NULL;

CREATE TABLE order_event_inbox (
    consumer text NOT NULL,
    event_id uuid NOT NULL,
    aggregate_id text NOT NULL,
    event_sequence bigint NOT NULL CHECK (event_sequence > 0),
    processed_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (consumer, event_id),
    UNIQUE (consumer, aggregate_id, event_sequence)
);

CREATE TABLE order_event_quarantine (
    consumer text NOT NULL,
    topic text NOT NULL,
    partition_id integer NOT NULL,
    record_offset bigint NOT NULL,
    reason text NOT NULL,
    rejected_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (consumer, topic, partition_id, record_offset)
);

CREATE TABLE order_event_replay (
    replay_id uuid PRIMARY KEY,
    event_id uuid NOT NULL REFERENCES order_event_outbox (event_id),
    consumer text NOT NULL,
    requested_by text NOT NULL,
    applied boolean NOT NULL,
    replayed_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
