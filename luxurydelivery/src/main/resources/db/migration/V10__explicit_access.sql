CREATE TABLE restaurant_membership (
    id uuid PRIMARY KEY,
    user_id bigint NOT NULL REFERENCES usuario (id),
    restaurant_id bigint NOT NULL REFERENCES restaurant (id),
    role varchar(255) NOT NULL CHECK (role IN ('RESTAURANT_ADMIN', 'KITCHEN', 'DISPATCHER', 'SUPPORT')),
    UNIQUE (user_id, restaurant_id, role)
);

CREATE TABLE global_role_grant (
    id uuid PRIMARY KEY,
    user_id bigint NOT NULL REFERENCES usuario (id),
    role varchar(255) NOT NULL CHECK (role IN ('PLATFORM_ADMIN', 'RIDER')),
    UNIQUE (user_id, role)
);

CREATE TABLE access_invitation (
    id uuid PRIMARY KEY,
    issuer_id bigint NOT NULL REFERENCES usuario (id),
    user_id bigint NOT NULL REFERENCES usuario (id),
    restaurant_id bigint REFERENCES restaurant (id),
    role varchar(255) NOT NULL,
    token_digest varchar(64) NOT NULL UNIQUE,
    expires_at timestamp(6) with time zone NOT NULL,
    accepted_at timestamp(6) with time zone,
    revoked_at timestamp(6) with time zone,
    CHECK (issuer_id <> user_id),
    CHECK (accepted_at IS NULL OR revoked_at IS NULL),
    CHECK ((restaurant_id IS NULL AND role = 'RIDER')
        OR (restaurant_id IS NOT NULL AND role IN ('RESTAURANT_ADMIN', 'KITCHEN', 'DISPATCHER', 'SUPPORT')))
);

CREATE TABLE access_audit (
    id uuid PRIMARY KEY,
    action varchar(255) NOT NULL CHECK (action IN
        ('GRANTED', 'REVOKED', 'MOVED', 'INVITED', 'INVITATION_ACCEPTED', 'INVITATION_REVOKED')),
    actor_id bigint NOT NULL,
    user_id bigint NOT NULL,
    role varchar(255) NOT NULL,
    from_restaurant_id bigint,
    to_restaurant_id bigint,
    invitation_id uuid,
    occurred_at timestamp(6) with time zone NOT NULL
);

CREATE INDEX access_audit_user_time_idx ON access_audit (user_id, occurred_at);

-- Legacy CRUD could store raw passwords. Discard them and require a credential reset.
UPDATE usuario
SET password = NULL, credentials_non_expired = false
WHERE password IS NOT NULL AND password !~ '^[$]2[aby][$][0-9]{2}[$][./A-Za-z0-9]{53}$';

-- UserRole legacy persists ordinal values. Require both the old subtype and authority.
INSERT INTO global_role_grant (id, user_id, role)
SELECT gen_random_uuid(), id, 'PLATFORM_ADMIN'
FROM admin WHERE EXISTS (SELECT 1 FROM user_roles WHERE user_id = admin.id AND roles = 0);

INSERT INTO global_role_grant (id, user_id, role)
SELECT gen_random_uuid(), id, 'RIDER'
FROM rider WHERE EXISTS (SELECT 1 FROM user_roles WHERE user_id = rider.id AND roles = 3);

-- is_boss does not distinguish an administrator from other legacy kitchen staff.
INSERT INTO restaurant_membership (id, user_id, restaurant_id, role)
SELECT gen_random_uuid(), id, restaurant_id, 'KITCHEN'
FROM employee
WHERE restaurant_id IS NOT NULL AND restaurant_id <> 999999999999
  AND EXISTS (SELECT 1 FROM user_roles WHERE user_id = employee.id AND roles = 2);
