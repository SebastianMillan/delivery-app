CREATE TABLE verified_delivery_address (
    id uuid PRIMARY KEY,
    client_id bigint NOT NULL REFERENCES client (id) ON DELETE CASCADE,
    street varchar(160) NOT NULL,
    city varchar(80) NOT NULL,
    postal_code varchar(5) NOT NULL CHECK (postal_code ~ '^[0-9]{5}$'),
    instructions varchar(300) NOT NULL,
    longitude double precision NOT NULL CHECK (longitude BETWEEN -180 AND 180),
    latitude double precision NOT NULL CHECK (latitude BETWEEN -90 AND 90)
);

CREATE INDEX verified_delivery_address_client_idx ON verified_delivery_address (client_id);
