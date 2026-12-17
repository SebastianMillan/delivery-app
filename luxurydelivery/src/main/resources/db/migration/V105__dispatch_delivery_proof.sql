CREATE TABLE dispatch_delivery_proof (
    assignment_id uuid PRIMARY KEY REFERENCES dispatch_offer (assignment_id),
    pickup_request_id uuid NOT NULL,
    expires_at timestamptz NOT NULL,
    failed_request_ids uuid[] NOT NULL DEFAULT '{}',
    delivery_request_id uuid,
    consumed_at timestamptz,
    CHECK (cardinality(failed_request_ids) <= 3),
    CHECK ((delivery_request_id IS NULL) = (consumed_at IS NULL))
);
