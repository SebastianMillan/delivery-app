CREATE TABLE assignment_message (
    assignment_id uuid NOT NULL REFERENCES dispatch_offer (assignment_id),
    sequence integer NOT NULL CHECK (sequence BETWEEN 1 AND 500),
    message_id uuid NOT NULL UNIQUE,
    actor_id bigint NOT NULL REFERENCES usuario (id),
    client_message_id uuid NOT NULL,
    sender text NOT NULL CHECK (sender IN ('CLIENT', 'RIDER')),
    message_text text NOT NULL CHECK (char_length(message_text) BETWEEN 1 AND 1000),
    created_at timestamptz NOT NULL,
    PRIMARY KEY (assignment_id, sequence),
    UNIQUE (assignment_id, actor_id, client_message_id)
);
