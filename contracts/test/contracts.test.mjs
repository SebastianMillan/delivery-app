import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { test } from 'node:test';
import { Parser } from '@asyncapi/parser';
import Ajv2020 from 'ajv/dist/2020.js';
import addFormats from 'ajv-formats';
import { parse } from 'yaml';
import { exchanges, getExchange, openapi, operations } from '../fixtures/load.mjs';
import events from '../fixtures/events.json' with { type: 'json' };
import identities from '../fixtures/identities.json' with { type: 'json' };

const asyncSource = await readFile(new URL('../asyncapi.yaml', import.meta.url), 'utf8');
const asyncapi = parse(asyncSource);

function resolve(spec, element) {
  if (!element.$ref) return element;
  assert.match(element.$ref, /^#\/components\//);
  return element.$ref.slice(2).split('/').reduce((value, key) => value[key], spec);
}

function schemaValidator(spec) {
  const ajv = new Ajv2020({ allErrors: true, strictTypes: false });
  addFormats(ajv);
  ajv.addKeyword('components');
  ajv.addKeyword('example');
  const validators = new Map();

  return schema => {
    if (!validators.has(schema)) {
      validators.set(schema, ajv.compile({ ...schema, components: { schemas: spec.components.schemas } }));
    }
    return validators.get(schema);
  };
}

const httpValidator = schemaValidator(openapi);
const eventValidator = schemaValidator(asyncapi);

function conforms(validator, schema, value, context) {
  const valid = validator(schema);
  assert.ok(valid(value), `${context}: ${JSON.stringify(valid.errors)}`);
}

test('todas las fixtures reproducen parámetros, cuerpo, estado y headers del OpenAPI', () => {
  assert.equal(new Set(exchanges.map(({ name }) => name)).size, exchanges.length);
  assert.deepEqual(new Set(exchanges.map(({ operationId }) => operationId)), new Set(operations.keys()));

  for (const exchange of exchanges) {
    const { name, operationId, actor, parameters = {}, body, response } = exchange;
    const route = operations.get(operationId);
    if (actor) assert.ok(Object.hasOwn(identities, actor), name);
    const expectedParameters = new Map(
      route.parameters.map(element => {
        const parameter = resolve(openapi, element);
        return [`${parameter.in}:${parameter.name}`, parameter];
      }),
    );
    for (const [location, values] of Object.entries(parameters)) {
      for (const [key, value] of Object.entries(values)) {
        const parameter = expectedParameters.get(`${location}:${key}`);
        assert.ok(parameter, `${name}: parámetro desconocido ${location}:${key}`);
        conforms(httpValidator, parameter.schema, value, `${name}: ${key}`);
        expectedParameters.delete(`${location}:${key}`);
      }
    }
    for (const parameter of expectedParameters.values()) {
      assert.ok(!parameter.required, `${name}: parámetro obligatorio ausente ${parameter.name}`);
    }

    const requestBody = route.operation.requestBody;
    if (requestBody) {
      conforms(httpValidator, requestBody.content['application/json'].schema, body, `${name}: petición`);
    } else {
      assert.equal(body, undefined, name);
    }

    const responseSpec = route.operation.responses[response.status];
    assert.ok(responseSpec, `${name}: estado ${response.status} no documentado`);
    const { content, headers = {} } = resolve(openapi, responseSpec);
    const replay = getExchange(name);
    assert.doesNotMatch(replay.request.url, /[{}]/, name);
    for (const [key, header] of Object.entries(headers)) {
      if (header.required || Object.hasOwn(replay.response.headers, key)) {
        conforms(httpValidator, header.schema, replay.response.headers[key], `${name}: ${key}`);
      }
    }
    if (content) {
      const schema = content[replay.response.headers['Content-Type']]?.schema;
      assert.ok(schema, `${name}: media type no documentado`);
      conforms(httpValidator, schema, response.body, `${name}: respuesta`);
    } else {
      assert.equal(response.body, undefined, name);
    }
    if (response.status >= 400) assert.equal(response.body.status, response.status, name);
    if (parameters.query?.view && response.status === 200) {
      const views = response.body.items ?? [response.body];
      assert.ok(views.every(item => item.view === parameters.query.view), name);
    }
  }
});

test('compra, cocina y reparto son un recorrido reproducible con el mismo pedido', () => {
  const quote = getExchange('quote').response.body;
  const start = getExchange('checkout-start');
  const retry = getExchange('checkout-retry');
  const paid = getExchange('checkout-paid').response.body;
  const kitchenQueue = getExchange('kitchen-queue').response.body;
  const late = getExchange('checkout-late-charge').response.body;

  assert.equal(start.request.body.quoteId, quote.quoteId);
  assert.equal(start.request.body.cartRevision, quote.cartRevision);
  assert.deepEqual(start.request, retry.request);
  assert.deepEqual(start.response.body, retry.response.body);
  assert.equal(paid.checkoutId, start.response.body.checkoutId);
  assert.equal(paid.orderId, kitchenQueue.items[0].orderId);
  assert.equal(quote.totals.totalMinor, quote.totals.subtotalMinor + quote.totals.deliveryFeeMinor);
  assert.equal(start.response.body.orderId, null);
  assert.equal(late.orderId, null);
  assert.equal(late.refundStatus, 'REFUND_PENDING');
  assert.equal(quote.restaurantId, kitchenQueue.items[0].restaurantId);

  const offer = getExchange('rider-accept');
  const pickup = getExchange('rider-pickup');
  const delivery = getExchange('rider-deliver');
  const pin = getExchange('client-pin').response.body.pin;
  assert.equal(offer.response.body.assignmentId, pickup.response.body.assignmentId);
  assert.equal(pickup.response.body.version, delivery.request.body.expectedVersion);
  assert.equal(delivery.request.body.pin, pin);
  assert.equal(delivery.response.body.orderId, paid.orderId);
  assert.equal(delivery.response.body.orderState, getExchange('client-delivered').response.body.state);
  assert.equal(getExchange('rider-offer-lost').response.status, 409);

  for (const status of [401, 403, 404, 409, 422]) {
    assert.ok(exchanges.some(exchange => exchange.response.status === status), `falta ejemplo ${status}`);
  }
});

test('la bandeja del cliente solo proyecta los estados públicos y mantiene su identidad entre páginas', () => {
  const first = getExchange('order-notices-first-page');
  const last = getExchange('order-notices-last-page');
  assert.deepEqual(operations.get('listMyOrderNotices').operation.security, [{ legacyBearer: [] }]);
  assert.equal(first.actor, 'client');
  assert.equal(last.actor, first.actor);
  assert.equal(first.response.body.hasNext, true);
  assert.equal(last.response.body.hasNext, false);
  const expected = events.map(({ value }) => value)
    .filter(({ eventType }) => ['order.created', 'order.state-changed'].includes(eventType))
    .map(({ eventId, aggregateId, occurredAt, payload }) => ({ eventId, orderId: aggregateId, occurredAt, state: payload.state }))
    .reverse();
  assert.deepEqual([...first.response.body.items, ...last.response.body.items], expected);
});

test('el chat usa la asignación vigente, conserva el reintento y solo publica su referencia', () => {
  const { assignmentId } = getExchange('rider-accept').response.body;
  assert.deepEqual(getExchange('client-chat-assignment').response.body, { assignmentId });
  const send = getExchange('client-chat-send');
  assert.deepEqual(getExchange('client-chat-retry'), send);
  assert.equal(getExchange('client-chat-key-conflict').response.status, 409);
  const history = getExchange('rider-chat-history');
  assert.match(history.request.url, new RegExp(`/assignments/${assignmentId}/messages\\?`));
  assert.deepEqual(history.response.body.items, [send.response.body]);
  assert.equal(history.response.body.nextAfter, send.response.body.sequence);
  assert.equal(getExchange('rider-chat-closed').response.status, 404);
  const replacement = getExchange('client-chat-reassigned');
  assert.notEqual(replacement.response.body.assignmentId, assignmentId);
  assert.deepEqual(getExchange('rider-chat-new-thread').response.body, { items: [], nextAfter: 0, hasNext: false });
  const event = events.find(({ value }) => value.eventType === 'message.created').value;
  assert.deepEqual(event.payload, { messageId: send.response.body.messageId });
  assert.equal(event.occurredAt, send.response.body.createdAt);
  for (const id of ['getOrderChatAssignment', 'listAssignmentMessages', 'sendAssignmentMessage']) {
    assert.deepEqual(operations.get(id).operation.security, [{ legacyBearer: [] }]);
  }
});

test('el seguimiento conserva la muestra del encargo y distingue cuándo deja de estar disponible', () => {
  const { assignmentId } = getExchange('rider-pickup').response.body;
  const sent = getExchange('rider-tracking-send');
  const current = getExchange('client-tracking-current').response.body;
  const stale = getExchange('rider-tracking-last-known').response.body;
  const unavailable = getExchange('client-tracking-unavailable').response.body;
  assert.deepEqual(sent, getExchange('rider-tracking-retry'));
  assert.equal(sent.request.url, `/api/v1/assignments/${assignmentId}/location`);
  assert.equal(sent.response.body, undefined);
  assert.deepEqual(current.position, sent.request.body);
  assert.deepEqual(stale.position, current.position);
  assert.equal(current.status, 'CURRENT');
  assert.equal(stale.status, 'LAST_KNOWN');
  assert.deepEqual(unavailable, { assignmentId, status: 'UNAVAILABLE', position: null, ageSeconds: null });
  assert.equal(getExchange('rider-tracking-rate-limited').response.headers['Retry-After'], '5');
  assert.equal(getExchange('rider-tracking-closed').response.status, 404);
  const validates = httpValidator(openapi.components.schemas.AssignmentLocation);
  assert.equal(validates({ ...current, status: 'UNAVAILABLE' }), false);
  assert.equal(validates({ ...unavailable, status: 'CURRENT' }), false);
});

test('el catálogo conserva la exploración por CP y admite consultas por dirección propia', () => {
  for (const operationId of ['listPublicRestaurants', 'getPublicMenu']) {
    const route = operations.get(operationId);
    const menu = operationId === 'getPublicMenu';
    assert.deepEqual(route.operation.security, [{}, { legacyBearer: [] }]);
    const query = route.parameters.map(element => resolve(openapi, element)).filter(({ in: location }) => location === 'query');
    const filter = menu ? 'categoryId' : 'typeId';
    assert.deepEqual(query.map(({ name }) => name).sort(), [filter, 'addressId', 'page', 'postalCode', 'search', 'size'].sort());
    assert.ok(query.every(({ required }) => !required));
  }
  for (const operationId of ['listCatalogProducts', 'createCatalogRestaurant', 'deactivateCatalogRestaurant',
    'createCatalogDish', 'setCatalogPublication']) {
    assert.deepEqual(operations.get(operationId).operation.security, [{ legacyBearer: [] }]);
  }

  const { schemas } = openapi.components;
  const listed = getExchange('public-catalog-search').response.body.items[0];
  const { request, response: { body: shown } } = getExchange('public-menu-paused');
  const after = getExchange('public-menu-filtered-sold-out');
  assert.equal(listed.restaurantId, shown.restaurant.restaurantId);
  assert.equal(listed.deliveryStatus, 'OPEN');
  assert.equal(shown.restaurant.deliveryStatus, 'PAUSED');
  assert.equal(shown.restaurant.deliveryFeeMinor, null);
  assert.equal(shown.items[0].productId, getExchange('catalog-dish-sold-out').response.body.productId);
  assert.deepEqual(after.request, request);
  assert.deepEqual(after.response.body.items, []);
  assert.equal(after.response.body.emptyState.code, 'NO_FILTER_RESULTS');
  assert.equal(getExchange('public-catalog-no-postal-results').response.body.emptyState.code, 'NO_POSTAL_RESULTS');
  assert.equal(getExchange('public-menu-outside-postal-code').response.body.code, 'catalog.not-found');

  for (const exchange of exchanges.filter(({ operationId }) => ['getPublicMenu', 'listPublicRestaurants'].includes(operationId))) {
    const { addressId, postalCode } = exchange.parameters.query;
    assert.notEqual(Boolean(addressId), Boolean(postalCode), exchange.name);
    if (exchange.response.status === 200) {
      const { coverageMode } = exchange.response.body;
      assert.equal(coverageMode, addressId ? 'VERIFIED_ADDRESS' : 'APPROXIMATE_POSTAL_CODE');
      if (addressId) assert.equal(exchange.actor, 'client');
    }
  }
  const precise = getExchange('public-menu-verified-address').response.body;
  assert.equal(precise.restaurant.deliveryFeeMinor, getExchange('coverage-inside').response.body.deliveryFeeMinor);
  const closed = getExchange('public-menu-verified-closed').response.body;
  assert.equal(closed.emptyState.code, 'DELIVERY_UNAVAILABLE');
  assert.deepEqual(closed.items, []);
  assert.equal(getExchange('public-menu-verified-no-session').response.body.code, 'auth.session-required');

  const validMenu = httpValidator(schemas.PublicMenuPage);
  const validVerifiedMenu = httpValidator(schemas.PublicVerifiedMenuPage);
  assert.equal(validMenu(precise), false);
  assert.equal(validVerifiedMenu(shown), false);
  assert.equal(validMenu({ ...closed, coverageMode: 'APPROXIMATE_POSTAL_CODE' }), false);
  const list = getExchange('public-catalog-search').response.body;
  const preciseList = getExchange('public-catalog-verified-address').response.body;
  assert.equal(preciseList.items[0].deliveryFeeMinor, precise.restaurant.deliveryFeeMinor);
  assert.equal(getExchange('public-catalog-no-address-results').response.body.emptyState.code, 'NO_ADDRESS_RESULTS');
  assert.equal(httpValidator(schemas.PublicRestaurantPage)(preciseList), false);
  const validVerifiedList = httpValidator(schemas.PublicVerifiedRestaurantPage);
  assert.equal(validVerifiedList(list), false);
  assert.equal(validVerifiedList({ ...preciseList, items: [{ ...preciseList.items[0], deliveryStatus: 'PAUSED' }] }), false);
  assert.equal(validVerifiedList({ ...preciseList, addressId: '00000000-0000-4000-8000-000000000001' }), false);
  assert.equal(validVerifiedMenu({ ...precise, addressId: '00000000-0000-4000-8000-000000000001' }), false);
  assert.equal(validVerifiedMenu({ ...precise, point: { latitude: 0, longitude: 0 } }), false);
  assert.equal(validMenu({ ...shown, restaurant: { ...shown.restaurant, pickupAddress: 'Calle ficticia 1' } }), false);
  assert.equal(validMenu({ ...shown, restaurant: { ...shown.restaurant, staff: [] } }), false);
  assert.equal(validMenu({ ...shown, items: [{ ...shown.items[0], status: 'DRAFT' }] }), false);
});

test('despacho selecciona referencias opacas para emitir ofertas', () => {
  const first = getExchange('dispatch-eligible-riders-first-page').response.body;
  const last = getExchange('dispatch-eligible-riders-last-page').response.body;
  for (const [page, name] of [[first, 'dispatch-offer'], [last, 'dispatch-other-offer']]) {
    assert.deepEqual(page.items, [{ riderId: getExchange(name).request.body.riderId }]);
  }
  assert.equal(first.hasNext, true);
  assert.equal(last.hasNext, false);
  assert.equal(getExchange('dispatch-eligible-riders-outside-scope').response.body.code, 'dispatch.not-found');

  const validPage = httpValidator(openapi.components.schemas.EligibleRiderPage);
  assert.equal(validPage({ ...first, items: [{ riderId: 105 }] }), false);
  assert.equal(validPage({ ...first, items: [{ ...first.items[0], name: 'Rider ficticio' }] }), false);
  assert.equal(validPage({ ...first, items: [{ ...first.items[0], latitude: 0 }] }), false);
});

test('el OpenAPI rechaza datos de entrega fuera de su vista y exige PIN para entregar', () => {
  const { schemas } = openapi.components;
  const queue = getExchange('kitchen-queue').response.body;
  const dispatchQueue = getExchange('dispatch-queue').response.body;
  const offer = getExchange('dispatch-offer').response.body;
  const assignment = getExchange('rider-deliver').response.body;
  const pickup = getExchange('rider-pickup');
  const street = { line: 'Calle Ficticia del Cliente 2', locality: 'Sevilla', postalCode: '41001' };
  assert.equal(httpValidator(schemas.KitchenOrder)({ ...queue.items[0], deliveryAddress: street }), false);
  assert.equal(httpValidator(schemas.KitchenOrder)({ ...queue.items[0], paymentStatus: 'CAPTURED' }), false);
  assert.equal(httpValidator(schemas.DispatchOrder)({ ...dispatchQueue.items[0], deliveryAddress: street }), false);
  assert.equal(httpValidator(schemas.Offer)({ ...offer, deliveryAddress: street }), false);
  assert.equal(httpValidator(schemas.Assignment)({ ...assignment, deliveryAddress: street }), false);
  assert.equal(httpValidator(schemas.Assignment)({ ...pickup.response.body, pin: '042830' }), false);
  assert.deepEqual(pickup.response.body.availableActions, ['DELIVER']);
  const command = getExchange('rider-deliver').request.body;
  const { pin, ...withoutPin } = command;
  assert.equal(httpValidator(schemas.AssignmentActionRequest)(withoutPin), false);
  assert.equal(httpValidator(schemas.AssignmentActionRequest)({ ...command, pin: Number(pin) }), false);
  assert.equal(getExchange('rider-expired-pin').response.body.code, 'delivery.pin-expired');
  assert.equal(getExchange('rider-pin-attempts-exhausted').response.status, 429);
  const late = getExchange('checkout-late-charge').response.body;
  assert.equal(httpValidator(schemas.Checkout)({ ...late, orderId: '201' }), false);
  assert.equal(httpValidator(schemas.Checkout)({ ...late, refundStatus: 'NONE' }), false);
});

test('AsyncAPI es válido y las fixtures son eventos de pedido ordenados y sin PII', async () => {
  const { document, diagnostics } = await new Parser().parse(asyncSource);
  assert.ok(document, JSON.stringify(diagnostics));
  assert.deepEqual(diagnostics.filter(({ severity }) => severity <= 1), []);

  const message = asyncapi.components.messages.OrderEvent;
  const topic = asyncapi.channels.orderEvents.address;
  assert.equal(topic, 'orders.events.v1');
  for (const [index, { key, value }] of events.entries()) {
    conforms(eventValidator, message.bindings.kafka.key, key, `clave Kafka ${index}`);
    conforms(eventValidator, message.payload, value, `evento Kafka ${index}`);
    assert.equal(key, value.aggregateId);
    assert.equal(value.eventSequence, index + 1);
    if (index > 0) {
      assert.equal(key, events[index - 1].key);
      assert.ok(value.aggregateVersion >= events[index - 1].value.aggregateVersion);
      assert.ok(Date.parse(value.occurredAt) >= Date.parse(events[index - 1].value.occurredAt));
    }
  }
  assert.equal(new Set(events.map(({ value }) => value.eventId)).size, events.length);
  assert.equal(events.at(-1).value.aggregateVersion, getExchange('client-delivered').response.body.version);
  assert.equal(events.at(-1).value.payload.state, getExchange('client-delivered').response.body.state);

  const validEvent = eventValidator(message.payload);
  const assigned = events.find(({ value }) => value.eventType === 'dispatch.assignment-accepted').value;
  const acceptance = getExchange('rider-accept');
  const ready = getExchange('kitchen-ready');
  assert.equal(assigned.correlationId, acceptance.request.body.requestId);
  assert.deepEqual(assigned.payload, { assignmentId: acceptance.response.body.assignmentId });
  assert.equal(assigned.aggregateVersion, getExchange('kitchen-accept').response.body.version + 1);
  assert.equal(ready.request.body.expectedVersion, assigned.aggregateVersion);
  assert.equal(getExchange('rider-offer-expired').response.body.code, 'dispatch.offer-closed');
  const pickup = events.find(({ value }) => value.payload.state === 'ON_DELIVERY').value;
  const expiresAt = getExchange('client-pin').response.body.expiresAt;
  assert.equal(Date.parse(expiresAt) - Date.parse(pickup.occurredAt), 30 * 60 * 1000);
  assert.equal(events.at(-1).value.correlationId, getExchange('rider-deliver').request.body.requestId);
  const created = events[0].value;
  const expired = { ...events[1].value, correlationId: created.correlationId, payload: { state: 'CANCELLED' } };
  assert.equal(validEvent(expired), true);
  assert.equal(expired.eventSequence, created.eventSequence + 1);
  assert.equal(validEvent({ ...expired, payload: { ...expired.payload, refundStatus: 'REFUND_PENDING' } }), false);
  assert.equal(validEvent({ ...created, schemaVersion: 2 }), false);
  assert.equal(validEvent({ ...created, eventType: 'message.created' }), false);
  assert.equal(validEvent({ ...created, address: 'Dirección ficticia' }), false);
  for (const { value } of events) {
    for (const field of ['deliveryAddress', 'latitude', 'text', 'pin', 'paymentUrl', 'customerName']) {
      const withExtraField = { ...value, payload: { ...value.payload, [field]: 'Dato ficticio' } };
      assert.equal(validEvent(withExtraField), false, `${value.eventType}: ${field}`);
    }
  }
});
