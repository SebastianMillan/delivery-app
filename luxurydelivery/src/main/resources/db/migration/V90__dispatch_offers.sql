CREATE TABLE dispatch_availability (
    rider_id bigint PRIMARY KEY REFERENCES usuario (id),
    restaurant_id bigint NOT NULL REFERENCES restaurant (id),
    available boolean NOT NULL
);

CREATE TABLE dispatch_offer (
    id uuid PRIMARY KEY,
    order_id bigint NOT NULL REFERENCES orders (id),
    rider_id bigint NOT NULL REFERENCES usuario (id),
    restaurant_id bigint NOT NULL REFERENCES restaurant (id),
    issued_by bigint NOT NULL REFERENCES usuario (id),
    issue_request_id uuid NOT NULL,
    issue_order_version bigint NOT NULL CHECK (issue_order_version >= 0),
    expires_at timestamptz NOT NULL,
    status text NOT NULL DEFAULT 'PENDING'
        CHECK (status IN ('PENDING', 'ACCEPTED', 'DECLINED', 'EXPIRED', 'INVALIDATED')),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    response_request_id uuid,
    response_offer_version bigint,
    assignment_id uuid UNIQUE,
    released_at timestamptz,
    UNIQUE (order_id, issued_by, issue_request_id),
    CHECK ((status = 'ACCEPTED') = (assignment_id IS NOT NULL)),
    CHECK ((status IN ('ACCEPTED', 'DECLINED')) = (response_request_id IS NOT NULL)),
    CHECK ((response_request_id IS NULL) = (response_offer_version IS NULL)),
    CHECK (released_at IS NULL OR assignment_id IS NOT NULL)
);

CREATE UNIQUE INDEX dispatch_offer_pending_pair ON dispatch_offer (order_id, rider_id) WHERE status = 'PENDING';
CREATE UNIQUE INDEX dispatch_offer_active_order ON dispatch_offer (order_id)
    WHERE assignment_id IS NOT NULL AND released_at IS NULL;
CREATE UNIQUE INDEX dispatch_offer_active_rider ON dispatch_offer (rider_id)
    WHERE assignment_id IS NOT NULL AND released_at IS NULL;
CREATE INDEX dispatch_offer_due ON dispatch_offer (expires_at, id) WHERE status = 'PENDING';
CREATE INDEX dispatch_offer_order_page ON dispatch_offer (order_id, expires_at DESC, id DESC);
CREATE INDEX dispatch_offer_rider_page ON dispatch_offer (rider_id, expires_at DESC, id DESC)
    WHERE status = 'PENDING';
