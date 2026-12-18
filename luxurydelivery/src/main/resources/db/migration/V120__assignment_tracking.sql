CREATE TABLE assignment_location (
    assignment_id uuid PRIMARY KEY REFERENCES dispatch_offer (assignment_id) ON DELETE CASCADE,
    sequence bigint NOT NULL CHECK (sequence BETWEEN 1 AND 9007199254740991),
    sampled_at timestamptz NOT NULL,
    received_at timestamptz NOT NULL,
    latitude double precision CHECK (latitude BETWEEN -90 AND 90),
    longitude double precision CHECK (longitude BETWEEN -180 AND 180),
    accuracy_meters double precision CHECK (accuracy_meters > 0 AND accuracy_meters <= 1000),
    CHECK ((latitude IS NULL) = (longitude IS NULL) AND (latitude IS NULL) = (accuracy_meters IS NULL))
);

CREATE INDEX assignment_location_expiry ON assignment_location (sampled_at) WHERE latitude IS NOT NULL;

CREATE FUNCTION forget_released_assignment_location() RETURNS trigger LANGUAGE plpgsql
SET search_path = delivery, pg_temp AS $$
BEGIN
    DELETE FROM assignment_location WHERE assignment_id = NEW.assignment_id;
    RETURN NULL;
END;
$$;

CREATE TRIGGER forget_released_assignment_location
    AFTER UPDATE OF released_at ON dispatch_offer
    FOR EACH ROW WHEN (OLD.released_at IS NULL AND NEW.released_at IS NOT NULL)
    EXECUTE FUNCTION forget_released_assignment_location();
