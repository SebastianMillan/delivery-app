\set ON_ERROR_STOP on
BEGIN;
CREATE SCHEMA auth_01_test;
SET LOCAL search_path TO auth_01_test, public;
\ir ../../../main/resources/db/migration/V1__baseline.sql

INSERT INTO restaurant (id, name, rating, active) VALUES
    (101, 'Sede 101', 0, true), (102, 'Sede 102', 0, true);
INSERT INTO usuario (id, username, password, active) VALUES
    (1, 'previous.admin', '$2a$12$4Za3wpeW9FpKTLFuThc./e.3iRceHb/dp/52qVKdtEBg2xmgAH0Ki', true),
    (2, 'legacy.boss', 'LegacyRawPassword!', true),
    (3, 'employee.with.admin.role', NULL, true),
    (4, 'sentinel.sede', NULL, true),
    (5, 'previous.rider', NULL, true),
    (6, 'admin.no.role', NULL, true),
    (7, 'legacy.other.kitchen', NULL, true);
INSERT INTO admin (id) VALUES (1), (6);
INSERT INTO employee (id, is_boss, restaurant_id) VALUES
    (2, true, 101), (3, false, 101), (4, true, 999999999999), (7, false, 102);
INSERT INTO rider (id) VALUES (5);
INSERT INTO user_roles (user_id, roles) VALUES
    (1, 0), (1, 0), (2, 2), (3, 0), (4, 2), (5, 3), (7, 2);

\ir ../../../main/resources/db/migration/V10__explicit_access.sql

DO $$
BEGIN
    IF (SELECT array_agg(user_id || ':' || role ORDER BY user_id) FROM global_role_grant)
            IS DISTINCT FROM ARRAY['1:PLATFORM_ADMIN', '5:RIDER']::text[] THEN
        RAISE EXCEPTION 'Asignaciones globales incorrectas';
    END IF;
    IF (SELECT array_agg(user_id || ':' || restaurant_id || ':' || role ORDER BY user_id) FROM restaurant_membership)
            IS DISTINCT FROM ARRAY['2:101:KITCHEN', '7:102:KITCHEN']::text[] THEN
        RAISE EXCEPTION 'Membresías incorrectas';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM usuario WHERE id = 2 AND password IS NULL AND NOT credentials_non_expired)
       OR NOT EXISTS (SELECT 1 FROM usuario WHERE id = 1 AND password LIKE '$2a$%' AND credentials_non_expired) THEN
        RAISE EXCEPTION 'Contraseñas legacy incorrectas tras migrar';
    END IF;
    IF (SELECT count(*) FROM usuario) <> 7 OR (SELECT count(*) FROM user_roles) <> 7 THEN
        RAISE EXCEPTION 'Las identidades o los roles legacy cambiaron';
    END IF;
END $$;

ROLLBACK;
