CREATE TABLE external_identity (
    id uuid PRIMARY KEY,
    issuer varchar(512) NOT NULL,
    subject varchar(255) NOT NULL,
    user_id bigint NOT NULL REFERENCES usuario (id) ON DELETE CASCADE,
    UNIQUE (issuer, subject)
);

CREATE INDEX external_identity_user_idx ON external_identity (user_id);
