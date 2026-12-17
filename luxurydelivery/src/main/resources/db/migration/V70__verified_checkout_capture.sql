ALTER TABLE orders ADD COLUMN verified_payment boolean NOT NULL DEFAULT false;

ALTER TABLE checkout_attempt
    ADD COLUMN payment_reference uuid UNIQUE,
    ADD COLUMN payment_requested_at timestamptz,
    ADD COLUMN charge_reference varchar(200),
    ADD COLUMN captured_at timestamptz,
    ADD COLUMN captured_amount_minor bigint,
    ADD COLUMN captured_currency varchar(3),
    ADD CONSTRAINT checkout_unique_charge UNIQUE (charge_reference),
    ADD CONSTRAINT checkout_payment_prepared CHECK (
        (payment_reference IS NULL) = (payment_requested_at IS NULL)
    ),
    ADD CONSTRAINT checkout_capture_evidence CHECK (
        (charge_reference IS NULL AND captured_at IS NULL
            AND captured_amount_minor IS NULL AND captured_currency IS NULL)
        OR (payment_reference IS NOT NULL AND charge_reference IS NOT NULL AND captured_at IS NOT NULL
            AND captured_amount_minor IS NOT NULL AND captured_amount_minor BETWEEN 0 AND 9007199254740991
            AND captured_currency IS NOT NULL AND captured_currency ~ '^[A-Z]{3}$'
            AND status IN ('COMPLETED', 'CLOSED_UNFULFILLED'))
    );
