-- Datos ficticios del perfil demo. Se cargan después del catálogo base de import.sql.

INSERT INTO usuario (id, username, name, surnames, email, password, created_at, active)
VALUES (101, 'demo.catalogo', 'Elena', 'Vega', 'demo.catalogo@example.test', '$2a$10$WmypLlYwxXoHAuIA75E.D.BTEpbikvO51JHhfTU9ClVsAWGGJ0Yj.', CURRENT_TIMESTAMP, TRUE);
INSERT INTO client (id, address) VALUES (101, 'Dirección ficticia de demostración');
INSERT INTO user_roles (roles, user_id) VALUES (1, 101);

INSERT INTO usuario (id, username, name, surnames, email, password, created_at, active)
VALUES (102, 'demo.admin', 'Clara', 'Ortega', 'demo.admin@example.test', '$2a$10$WmypLlYwxXoHAuIA75E.D.BTEpbikvO51JHhfTU9ClVsAWGGJ0Yj.', CURRENT_TIMESTAMP, TRUE);
INSERT INTO admin (id, pin) VALUES (102, '0000');
INSERT INTO user_roles (roles, user_id) VALUES (0, 102);

INSERT INTO usuario (id, username, name, surnames, email, password, created_at, active) VALUES
  (103, 'demo.cocina', 'Lara', 'Núñez', 'demo.cocina@example.test', '$2a$10$WmypLlYwxXoHAuIA75E.D.BTEpbikvO51JHhfTU9ClVsAWGGJ0Yj.', CURRENT_TIMESTAMP, TRUE),
  (104, 'demo.cocina.cadiz', 'Irene', 'Ruiz', 'demo.cocina.cadiz@example.test', '$2a$10$WmypLlYwxXoHAuIA75E.D.BTEpbikvO51JHhfTU9ClVsAWGGJ0Yj.', CURRENT_TIMESTAMP, TRUE),
  (105, 'demo.reparto', 'Álvaro', 'Díaz', 'demo.reparto@example.test', '$2a$10$WmypLlYwxXoHAuIA75E.D.BTEpbikvO51JHhfTU9ClVsAWGGJ0Yj.', CURRENT_TIMESTAMP, TRUE),
  (106, 'demo.reparto.2', 'Lucía', 'Martín', 'demo.reparto.2@example.test', '$2a$10$WmypLlYwxXoHAuIA75E.D.BTEpbikvO51JHhfTU9ClVsAWGGJ0Yj.', CURRENT_TIMESTAMP, TRUE),
  (107, 'demo.otrocliente', 'Mario', 'Soto', 'demo.otrocliente@example.test', '$2a$10$WmypLlYwxXoHAuIA75E.D.BTEpbikvO51JHhfTU9ClVsAWGGJ0Yj.', CURRENT_TIMESTAMP, TRUE),
  (108, 'demo.carta', 'Nora', 'Vidal', 'demo.carta@example.test', '$2a$10$WmypLlYwxXoHAuIA75E.D.BTEpbikvO51JHhfTU9ClVsAWGGJ0Yj.', CURRENT_TIMESTAMP, TRUE);
INSERT INTO user_roles (roles, user_id) VALUES (2, 103), (2, 104), (3, 105), (3, 106), (1, 107), (2, 108);
INSERT INTO rider (id, dni, location) VALUES (105, 'DEMO105', 'Sevilla'), (106, 'DEMO106', 'Sevilla');
INSERT INTO client (id, address) VALUES (107, 'Dirección ficticia de Cádiz');

INSERT INTO type (id, name, description, active) VALUES
  (101, 'Cocina de autor', 'Cocina contemporánea y menús de temporada', TRUE),
  (102, 'Marisquería atlántica', 'Especialidades de costa y conservas artesanales', TRUE),
  (103, 'Despensa ibérica', 'Selección de ibéricos y elaboraciones regionales', TRUE),
  (104, 'Pastelería artesanal', 'Repostería fina y bebidas de sobremesa', TRUE),
  (105, 'Pizza napolitana', 'Pizza de masa madre y horno de leña', TRUE),
  (106, 'Cocina japonesa', 'Sushi, nigiri y cocina de izakaya', TRUE),
  (107, 'Vegetariana', 'Cocina vegetal de temporada', TRUE);

-- Las cubiertas de demo se incluyen en el paquete web de la app de cliente.
INSERT INTO restaurant (id, name, type_id, description, location, rating, active, avatar) VALUES
  (101, 'Bruma de Luna', 101, 'Cocina de temporada de inspiración andaluza', 'Sevilla', 4.8, TRUE, 'demo-covers/bruma.webp'),
  (102, 'Marea de Sal', 102, 'Pescado de lonja y marisco atlántico', 'Cádiz', 4.9, TRUE, 'demo-covers/marea.webp'),
  (103, 'Almazara del Sur', 103, 'Ibéricos de dehesa y quesos de pequeños productores', 'Jerez de la Frontera', 4.7, TRUE, NULL),
  (104, 'Taller de Almendra', 104, 'Pastelería de obrador y café de especialidad', 'Sevilla', 4.8, TRUE, 'demo-covers/almendra.webp');

INSERT INTO restaurant (id, name, type_id, description, location, rating, active, avatar,
  delivery_accepting_orders, delivery_postal_code, delivery_pickup_address, delivery_opens_at,
  delivery_closes_at, delivery_fee, delivery_lead_minutes) VALUES
  (105, 'Forno de Triana', 105, 'Pizzas de fermentación lenta y bordes de horno de leña', 'Sevilla', 4.7, TRUE,
   'demo-covers/forno.webp', TRUE, '41001', 'Calle del Horno 6, Sevilla', '00:00', '00:00', 2.90, 25),
  (106, 'Koi del Sur', 106, 'Sushi preparado al momento y platos calientes de izakaya', 'Sevilla', 4.9, TRUE,
   'demo-covers/koi.webp', TRUE, '41001', 'Calle del Olivo 5, Sevilla', '00:00', '00:00', 3.90, 30),
  (107, 'Raíz y Huerta', 107, 'Verduras de temporada, legumbres y cocina vegetal', 'Sevilla', 4.6, TRUE,
   'demo-covers/raiz.webp', TRUE, '41001', 'Calle de la Huerta 10, Sevilla', '00:00', '00:00', 2.50, 20);

UPDATE restaurant SET delivery_accepting_orders = TRUE, delivery_postal_code = '41001',
  delivery_pickup_address = 'Calle del Laurel 8, Sevilla', delivery_opens_at = '00:00',
  delivery_closes_at = '00:00', delivery_fee = 4.50, delivery_lead_minutes = 35 WHERE id = 101;
UPDATE restaurant SET delivery_accepting_orders = TRUE, delivery_postal_code = '11001',
  delivery_pickup_address = 'Plaza de la Brisa 5, Cádiz', delivery_opens_at = '00:00',
  delivery_closes_at = '00:00', delivery_fee = 5.50, delivery_lead_minutes = 40 WHERE id = 102;
UPDATE restaurant SET delivery_accepting_orders = TRUE, delivery_postal_code = '41001',
  delivery_pickup_address = 'Calle del Azahar 7, Sevilla', delivery_opens_at = '00:00',
  delivery_closes_at = '00:00', delivery_fee = 3.50, delivery_lead_minutes = 25 WHERE id = 104;

INSERT INTO employee (id, dni, is_boss, restaurant_id) VALUES
  (103, 'DEMO103', FALSE, 101), (104, 'DEMO104', FALSE, 102), (108, 'DEMO108', FALSE, 102);

INSERT INTO global_role_grant (id, user_id, role) VALUES
  (RANDOM_UUID(), 102, 'PLATFORM_ADMIN'), (RANDOM_UUID(), 105, 'RIDER'), (RANDOM_UUID(), 106, 'RIDER');
INSERT INTO restaurant_membership (id, user_id, restaurant_id, role) VALUES
  (RANDOM_UUID(), 103, 101, 'KITCHEN'), (RANDOM_UUID(), 104, 102, 'KITCHEN'),
  (RANDOM_UUID(), 108, 102, 'RESTAURANT_ADMIN');

INSERT INTO category (id, restaurant_id, name, description, active, no_category) VALUES
  (101, 101, 'Menú de temporada', 'Platos principales de la carta de autor', TRUE, FALSE),
  (102, 102, 'Lonja atlántica', 'Pescados y mariscos seleccionados', TRUE, FALSE),
  (103, 103, 'Ibéricos y quesos', 'Selección de dehesa y quesos curados', TRUE, FALSE),
  (104, 104, 'Postres de obrador', 'Piezas individuales de pastelería', TRUE, FALSE),
  (105, 101, 'Bodega', 'Vinos, espumosos y generosos', TRUE, FALSE),
  (106, 104, 'Café e infusiones', 'Café frío, té y refrescos artesanales', TRUE, FALSE),
  (107, 105, 'Pizzas', 'Masa madre y horno de leña', TRUE, FALSE),
  (108, 106, 'Sushi', 'Nigiri y rollos preparados al momento', TRUE, FALSE),
  (109, 107, 'Platos de la huerta', 'Ensaladas y platos vegetales', TRUE, FALSE);

INSERT INTO allergen (id, name, description, active) VALUES
  (101, 'Huevo', 'Huevos y productos derivados', TRUE),
  (102, 'Frutos de cáscara', 'Almendras, avellanas, nueces y otros frutos de cáscara', TRUE),
  (103, 'Pescado', 'Pescados y productos derivados', TRUE),
  (104, 'Moluscos', 'Moluscos y productos derivados', TRUE),
  (105, 'Sulfitos', 'Dióxido de azufre y sulfitos', TRUE),
  (106, 'Sésamo', 'Semillas de sésamo y productos derivados', TRUE);

INSERT INTO product (id, name, description, price, category_id, active) VALUES
  (101, 'Arroz meloso de setas', 'Arroz de grano corto, boletus y lascas de parmesano', 24.50, 101, TRUE),
  (102, 'Carrillera ibérica al oloroso', 'Carrillera estofada con puré de apionabo', 29.00, 101, TRUE),
  (103, 'Risotto de trufa negra', 'Arroz carnaroli, mantequilla y trufa de temporada', 32.00, 101, TRUE),
  (104, 'Gilda de anchoa del Cantábrico', 'Anchoa curada, piparra y aceituna manzanilla', 9.50, 102, TRUE),
  (105, 'Tartar de atún rojo', 'Atún, aguacate, lima y aceite de oliva', 26.00, 102, TRUE),
  (106, 'Vieiras con mantequilla cítrica', 'Vieiras marcadas con limón y hierbas frescas', 25.50, 102, TRUE),
  (107, 'Ventresca de bonito en aceite', 'Conserva artesanal con aceite de oliva virgen extra', 18.00, 102, TRUE),
  (108, 'Jamón ibérico de bellota', 'Selección de 80 g cortada a cuchillo', 36.00, 103, TRUE),
  (109, 'Tabla de quesos de la sierra', 'Quesos de cabra y oveja con membrillo', 23.00, 103, TRUE),
  (110, 'Lomo ibérico de dehesa', 'Lomo curado y cortado fino, pieza de 80 g', 19.50, 103, TRUE),
  (111, 'Tarta vasca de queso', 'Porción cremosa con centro suave', 8.50, 104, TRUE),
  (112, 'Milhojas de vainilla', 'Hojaldre de mantequilla con crema de vainilla', 9.00, 104, TRUE),
  (113, 'Trufas de cacao y avellana', 'Seis piezas de cacao negro con praliné', 12.00, 104, TRUE),
  (114, 'Tarta de almendra y naranja', 'Bizcocho de almendra con naranja confitada', 8.00, 104, TRUE),
  (115, 'Fino en rama', 'Vino generoso seco de crianza biológica', 24.00, 105, TRUE),
  (116, 'Espumoso brut nature', 'Espumoso de larga crianza, sin azúcar añadido', 38.00, 105, TRUE),
  (117, 'Blanco atlántico', 'Vino blanco seco con final salino', 27.00, 105, TRUE),
  (118, 'Mosto de uva tinta', 'Mosto sin alcohol con notas de frutos rojos', 11.00, 105, TRUE),
  (119, 'Cold brew de especialidad', 'Café de origen único extraído en frío', 6.50, 106, TRUE),
  (120, 'Té blanco con bergamota', 'Infusión fría de té blanco y piel de bergamota', 6.00, 106, TRUE),
  (121, 'Tónica de romero y limón', 'Refresco artesanal sin alcohol', 5.50, 106, TRUE),
  (122, 'Margherita de búfala', 'Tomate San Marzano, mozzarella de búfala y albahaca', 15.50, 107, TRUE),
  (123, 'Pizza de setas asadas', 'Setas de temporada, scamorza y tomillo', 18.00, 107, TRUE),
  (124, 'Uramaki de salmón', 'Salmón, aguacate y pepino; ocho piezas', 17.50, 108, TRUE),
  (125, 'Nigiri de atún', 'Atún rojo sobre arroz de sushi; dos piezas', 8.00, 108, TRUE),
  (126, 'Ensalada de huerta y quinoa', 'Tomates, garbanzos, aguacate y quinoa con vinagreta de limón', 13.00, 109, TRUE),
  (127, 'Coliflor asada', 'Coliflor al horno con tahini de limón y hierbas frescas', 12.50, 109, TRUE);

INSERT INTO food (id, calories, food_portion) VALUES
  (101, 590, 'FULL'), (102, 720, 'FULL'), (103, 650, 'FULL'),
  (104, 130, 'TAPA'), (105, 320, 'HALF'), (106, 310, 'HALF'),
  (107, 340, 'HALF'), (108, 225, 'TAPA'), (109, 520, 'HALF'),
  (110, 285, 'TAPA'), (111, 390, 'TAPA'), (112, 365, 'TAPA'),
  (113, 420, 'TAPA'), (114, 335, 'TAPA'),
  (122, 740, 'FULL'), (123, 820, 'FULL'),
  (124, 465, 'FULL'), (125, 150, 'TAPA'),
  (126, 470, 'FULL'), (127, 360, 'HALF');

INSERT INTO drink (id, alcoholic, drink_size) VALUES
  (115, TRUE, 'MEDIUM'), (116, TRUE, 'MEDIUM'), (117, TRUE, 'MEDIUM'),
  (118, FALSE, 'MEDIUM'), (119, FALSE, 'SMALL'), (120, FALSE, 'SMALL'),
  (121, FALSE, 'SMALL');

INSERT INTO product_allergen (product_id, allergen_id) VALUES
  (101, 1), (102, 105), (103, 1),
  (104, 103), (105, 103), (106, 1), (106, 104), (107, 103),
  (109, 1), (111, 1), (111, 101), (112, 1), (112, 2), (112, 101),
  (113, 102), (114, 101), (114, 102), (115, 105), (116, 105), (117, 105),
  (122, 1), (122, 2), (123, 1), (123, 2), (124, 103), (125, 103), (127, 106);

INSERT INTO orders (id, version, state_order, payment_status, create_date,
  subtotal, delivery_fee, total, currency, active, restaurant_id, employee_id, client_id, rider_id, rider_accepted_at)
VALUES
  (201, 0, 'PENDING', 'AUTHORIZED', DATEADD('MINUTE', -14, CURRENT_TIMESTAMP), 24.50, 4.50, 29.00, 'EUR', TRUE, 101, NULL, 101, NULL, NULL),
  (202, 0, 'IN_KITCHEN', 'CAPTURED', DATEADD('MINUTE', -20, CURRENT_TIMESTAMP), 29.00, 4.50, 33.50, 'EUR', TRUE, 101, 103, 101, NULL, NULL),
  (203, 0, 'READY', 'CAPTURED', DATEADD('MINUTE', -30, CURRENT_TIMESTAMP), 32.00, 4.50, 36.50, 'EUR', TRUE, 101, 103, 101, 106, DATEADD('MINUTE', -10, CURRENT_TIMESTAMP)),
  (204, 0, 'ON_DELIVERY', 'CAPTURED', DATEADD('MINUTE', -40, CURRENT_TIMESTAMP), 24.50, 4.50, 29.00, 'EUR', TRUE, 101, 103, 101, 105, DATEADD('MINUTE', -20, CURRENT_TIMESTAMP)),
  (205, 0, 'DELIVERED', 'CAPTURED', DATEADD('MINUTE', -100, CURRENT_TIMESTAMP), 29.00, 4.50, 33.50, 'EUR', TRUE, 101, 103, 101, 105, DATEADD('MINUTE', -80, CURRENT_TIMESTAMP)),
  (206, 0, 'CANCELLED', 'RELEASED', DATEADD('MINUTE', -80, CURRENT_TIMESTAMP), 32.00, 4.50, 36.50, 'EUR', TRUE, 101, NULL, 101, NULL, NULL),
  (207, 0, 'ON_DELIVERY', 'CAPTURED', DATEADD('MINUTE', -52, CURRENT_TIMESTAMP), 24.50, 4.50, 29.00, 'EUR', TRUE, 101, 103, 101, 106, DATEADD('MINUTE', -32, CURRENT_TIMESTAMP)),
  (208, 0, 'NOT_DELIVERED', 'REFUND_PENDING', DATEADD('MINUTE', -120, CURRENT_TIMESTAMP), 29.00, 4.50, 33.50, 'EUR', TRUE, 101, 103, 101, 105, DATEADD('MINUTE', -100, CURRENT_TIMESTAMP)),
  (209, 0, 'PENDING', 'AUTHORIZED', DATEADD('MINUTE', -2, CURRENT_TIMESTAMP), 26.00, 5.50, 31.50, 'EUR', TRUE, 102, NULL, 107, NULL, NULL);

UPDATE orders SET delivery_street = 'Calle del Patio 12, 2.º A', delivery_city = 'Sevilla',
  delivery_postal_code = '41001', pickup_address = 'Calle del Laurel 8, Sevilla',
  accept_by = DATEADD('MINUTE', 10, create_date), estimated_from = DATEADD('MINUTE', 35, create_date),
  estimated_until = DATEADD('MINUTE', 50, create_date) WHERE id BETWEEN 201 AND 208;
UPDATE orders SET delivery_street = 'Calle Faro 4, bajo', delivery_city = 'Cádiz',
  delivery_postal_code = '11001', pickup_address = 'Plaza de la Brisa 5, Cádiz',
  accept_by = DATEADD('MINUTE', 10, create_date), estimated_from = DATEADD('MINUTE', 40, create_date),
  estimated_until = DATEADD('MINUTE', 55, create_date) WHERE id = 209;
UPDATE orders SET open_incident = 'La destinataria no responde al timbre.' WHERE id = 207;

INSERT INTO orderline (id, quantity, subtotal, product_name, unit_price, orders_id, product_id, active)
SELECT o.id, 1, p.price, p.name, p.price, o.id, p.id, TRUE FROM orders o
JOIN product p ON p.id = CASE o.id
  WHEN 201 THEN 101 WHEN 202 THEN 102 WHEN 203 THEN 103 WHEN 204 THEN 101 WHEN 205 THEN 102
  WHEN 206 THEN 103 WHEN 207 THEN 101 WHEN 208 THEN 102 WHEN 209 THEN 105 END
WHERE o.id BETWEEN 201 AND 209;
INSERT INTO orderline_allergen_snapshot (orderline_id, allergen_name)
SELECT l.id, a.name FROM orderline l JOIN product_allergen pa ON pa.product_id = l.product_id
JOIN allergen a ON a.id = pa.allergen_id WHERE l.id BETWEEN 201 AND 209;

INSERT INTO order_event (order_id, action, state_after, payment_after, occurred_at, actor_role, actor_id)
SELECT id, 'CREATED', 'PENDING', 'AUTHORIZED', create_date, 'CLIENT', client_id FROM orders WHERE id BETWEEN 201 AND 209;
INSERT INTO order_event (order_id, action, state_after, payment_after, occurred_at, actor_role, actor_id)
SELECT id, 'ACCEPT', 'IN_KITCHEN', 'CAPTURED', DATEADD('MINUTE', 2, create_date), 'EMPLOYEE', employee_id
FROM orders WHERE id IN (202, 203, 204, 205, 207, 208);
INSERT INTO order_event (order_id, action, state_after, payment_after, occurred_at, actor_role, actor_id, rider_id)
SELECT id, 'ASSIGN', 'IN_KITCHEN', 'CAPTURED', DATEADD('MINUTE', -1, rider_accepted_at), 'ADMIN', 102, rider_id
FROM orders WHERE id IN (203, 204, 205, 207, 208);
INSERT INTO order_event (order_id, action, state_after, payment_after, occurred_at, actor_role, actor_id, rider_id)
SELECT id, 'ACKNOWLEDGE_ASSIGNMENT', 'IN_KITCHEN', 'CAPTURED', rider_accepted_at, 'RIDER', rider_id, rider_id
FROM orders WHERE id IN (203, 204, 205, 207, 208);
INSERT INTO order_event (order_id, action, state_after, payment_after, occurred_at, actor_role, actor_id)
SELECT id, 'MARK_READY', 'READY', 'CAPTURED', DATEADD('MINUTE', 5, rider_accepted_at), 'EMPLOYEE', employee_id
FROM orders WHERE id IN (203, 204, 205, 207, 208);
INSERT INTO order_event (order_id, action, state_after, payment_after, occurred_at, actor_role, actor_id, rider_id)
SELECT id, 'PICK_UP', 'ON_DELIVERY', 'CAPTURED', DATEADD('MINUTE', 6, rider_accepted_at), 'RIDER', rider_id, rider_id
FROM orders WHERE id IN (204, 205, 207, 208);
INSERT INTO order_event (order_id, action, state_after, payment_after, occurred_at, actor_role, actor_id, reason) VALUES
  (205, 'DELIVER', 'DELIVERED', 'CAPTURED', DATEADD('MINUTE', -55, CURRENT_TIMESTAMP), 'RIDER', 105, NULL),
  (206, 'REJECT', 'CANCELLED', 'RELEASED', DATEADD('MINUTE', -74, CURRENT_TIMESTAMP), 'EMPLOYEE', 103, 'Producto agotado para este turno.'),
  (207, 'REPORT_INCIDENT', 'ON_DELIVERY', 'CAPTURED', DATEADD('MINUTE', -4, CURRENT_TIMESTAMP), 'RIDER', 106, 'La destinataria no responde al timbre.'),
  (208, 'REPORT_INCIDENT', 'ON_DELIVERY', 'CAPTURED', DATEADD('MINUTE', -78, CURRENT_TIMESTAMP), 'RIDER', 105, 'El paquete llegó dañado.'),
  (208, 'FAIL_DELIVERY', 'NOT_DELIVERED', 'REFUND_PENDING', DATEADD('MINUTE', -74, CURRENT_TIMESTAMP), 'ADMIN', 102, 'No se pudo completar la entrega; se tramita el reembolso.');
