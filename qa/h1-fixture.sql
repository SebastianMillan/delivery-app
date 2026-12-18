-- Cargar solo en una base PostgreSQL desechable ya migrada con Flyway.
BEGIN;
SET LOCAL search_path TO delivery, public;

-- Las cuentas usan la misma contraseña ficticia que el perfil demo.
INSERT INTO usuario (id, username, name, password, created_at, active) VALUES
  (101, 'demo.catalogo', 'Elena', '$2a$10$WmypLlYwxXoHAuIA75E.D.BTEpbikvO51JHhfTU9ClVsAWGGJ0Yj.', CURRENT_TIMESTAMP, TRUE),
  (103, 'demo.cocina', 'Lara', '$2a$10$WmypLlYwxXoHAuIA75E.D.BTEpbikvO51JHhfTU9ClVsAWGGJ0Yj.', CURRENT_TIMESTAMP, TRUE),
  (104, 'demo.despacho', 'Clara', '$2a$10$WmypLlYwxXoHAuIA75E.D.BTEpbikvO51JHhfTU9ClVsAWGGJ0Yj.', CURRENT_TIMESTAMP, TRUE),
  (105, 'demo.reparto', 'Álvaro', '$2a$10$WmypLlYwxXoHAuIA75E.D.BTEpbikvO51JHhfTU9ClVsAWGGJ0Yj.', CURRENT_TIMESTAMP, TRUE),
  (106, 'demo.reparto.2', 'Lucía', '$2a$10$WmypLlYwxXoHAuIA75E.D.BTEpbikvO51JHhfTU9ClVsAWGGJ0Yj.', CURRENT_TIMESTAMP, TRUE),
  (107, 'demo.otrocliente', 'Mario', '$2a$10$WmypLlYwxXoHAuIA75E.D.BTEpbikvO51JHhfTU9ClVsAWGGJ0Yj.', CURRENT_TIMESTAMP, TRUE);
INSERT INTO user_roles (roles, user_id) VALUES (1, 101), (2, 103), (2, 104), (3, 105), (3, 106), (1, 107);
INSERT INTO client (id) VALUES (101), (107);
INSERT INTO rider (id) VALUES (105), (106);
INSERT INTO global_role_grant (id, user_id, role) VALUES
  (gen_random_uuid(), 105, 'RIDER'), (gen_random_uuid(), 106, 'RIDER');

INSERT INTO restaurant (id, name, type_id, location, rating, active, delivery_postal_code, delivery_pickup_address)
VALUES (101, 'Bruma de Luna', 999999999999, 'Sevilla', 0, true, '41001', 'Sede sintética');
INSERT INTO category (id, restaurant_id, name, active, no_category) VALUES (101, 101, 'Menú QA', true, false);
INSERT INTO product (id, category_id, name, price, active) VALUES (101, 101, 'Arroz meloso de setas', 24.50, true);
INSERT INTO food (id, calories, food_portion) VALUES (101, 590, 'FULL');
INSERT INTO employee (id, is_boss, restaurant_id) VALUES (103, false, 101), (104, false, 101);
INSERT INTO restaurant_membership (id, user_id, restaurant_id, role) VALUES
  (gen_random_uuid(), 103, 101, 'KITCHEN'), (gen_random_uuid(), 104, 101, 'DISPATCHER');

INSERT INTO orders (id, restaurant_id, client_id, state_order, active, version, payment_status,
  create_date, pickup_address, delivery_street, delivery_city, delivery_postal_code, accept_by,
  estimated_from, estimated_until, subtotal, delivery_fee, total, currency)
VALUES (201, 101, 101, 'PENDING', true, 0, 'AUTHORIZED',
  statement_timestamp(), 'Sede sintética', 'Destino sintético', 'Sevilla', '41001',
  statement_timestamp() + interval '10 minutes', statement_timestamp() + interval '25 minutes',
  statement_timestamp() + interval '35 minutes', 24.50, 4.50, 29.00, 'EUR');
INSERT INTO orderline (orders_id, active, quantity, subtotal, unit_price, product_name, product_id)
VALUES (201, true, 1, 24.50, 24.50, 'Arroz meloso de setas', 101);
COMMIT;
