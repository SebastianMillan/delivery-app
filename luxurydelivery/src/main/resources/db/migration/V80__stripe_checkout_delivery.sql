CREATE TABLE stripe_checkout_payment (
    checkout_id uuid PRIMARY KEY REFERENCES checkout_attempt (id),
    payment_reference uuid NOT NULL UNIQUE REFERENCES checkout_attempt (payment_reference),
    stripe_account varchar(100) NOT NULL,
    amount_minor bigint NOT NULL CHECK (amount_minor BETWEEN 1 AND 9007199254740991),
    currency varchar(3) NOT NULL CHECK (currency = 'EUR'),
    pay_by timestamptz NOT NULL,
    first_submitted_at timestamptz,
    session_id varchar(200),
    payment_url text,
    payment_intent_id varchar(200),
    charge_id varchar(200),
    verified_at timestamptz,
    next_attempt_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    lease_token uuid,
    lease_until timestamptz,
    creation_blocked boolean NOT NULL DEFAULT false,
    last_failure varchar(40),
    finished_at timestamptz,
    UNIQUE (stripe_account, session_id),
    UNIQUE (stripe_account, charge_id),
    CHECK ((lease_token IS NULL) = (lease_until IS NULL)),
    CHECK (payment_url IS NULL OR session_id IS NOT NULL),
    CHECK ((charge_id IS NULL AND verified_at IS NULL AND payment_intent_id IS NULL)
        OR (charge_id IS NOT NULL AND verified_at IS NOT NULL AND payment_intent_id IS NOT NULL
            AND session_id IS NOT NULL))
);

CREATE INDEX stripe_payment_due ON stripe_checkout_payment (next_attempt_at, checkout_id)
    WHERE finished_at IS NULL;

CREATE TABLE stripe_webhook_inbox (
    stripe_account varchar(100) NOT NULL,
    event_id varchar(200) NOT NULL,
    event_type varchar(100) NOT NULL,
    checkout_id uuid NOT NULL,
    session_id varchar(200) NOT NULL,
    received_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (stripe_account, event_id)
);

CREATE INDEX stripe_webhook_checkout ON stripe_webhook_inbox (stripe_account, checkout_id, session_id);
