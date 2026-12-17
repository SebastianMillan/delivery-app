import assert from 'node:assert/strict';
import { randomUUID } from 'node:crypto';

const api = new URL(process.argv[2] ?? 'http://127.0.0.1:8080');
assert.equal(api.href, `http://127.0.0.1${api.port ? `:${api.port}` : ''}/`,
  'Usa una API demo local: http://127.0.0.1:<puerto>');

async function request(path, { status = 200, token, body } = {}) {
  const method = body === undefined ? 'GET' : 'POST';
  const headers = { Accept: 'application/json' };
  if (token) headers.Authorization = `Bearer ${token}`;
  if (body !== undefined) headers['Content-Type'] = 'application/json';
  const response = await fetch(new URL(path, api), {
    method, headers, body: JSON.stringify(body), redirect: 'error',
    signal: AbortSignal.timeout(10_000),
  });
  assert.equal(response.status, status, `${method} ${path}: se esperaba HTTP ${status}`);
  return response.json();
}

async function login(username) {
  const { token } = await request('/auth/login', {
    status: 201,
    body: { username, password: 'SoloDemo24!' },
  });
  assert.ok(typeof token === 'string' && token.length > 0, `Login demo: ${username}`);
  return token;
}

const cart = {
  restaurantId: 101,
  items: [{ productId: 101, quantity: 2 }],
  deliveryAddress: { street: 'Calle de prueba 12', city: 'Sevilla', postalCode: '41001' },
};

function command(order, action, fields = {}) {
  assert.ok(Number.isInteger(order.version), 'El pedido debe devolver una versión');
  return { requestId: randomUUID(), expectedVersion: order.version, action, ...fields };
}

function act(order, token, body, status = 200) {
  return request(`/orders/${order.id}/actions`, { token, body, status });
}

async function createOrder(customer) {
  const quote = await request('/orders/quote', { token: customer, body: cart });
  assert.equal(quote.currency, 'EUR');
  assert.equal(quote.total, 53.50);
  const body = { cart, quoteKey: quote.quoteKey, requestId: randomUUID() };
  const order = await request('/orders', { token: customer, body, status: 201 });
  assert.equal(order.stateOrder, 'PENDING');
  assert.equal(order.paymentStatus, 'AUTHORIZED');
  const retried = await request('/orders', { token: customer, body });
  assert.equal(retried.id, order.id);
  return order;
}

const [customer, otherCustomer, kitchen, otherKitchen, dispatch, rider, otherRider] =
  await Promise.all([
    'demo.catalogo', 'demo.otrocliente', 'demo.cocina', 'demo.cocina.cadiz',
    'demo.admin', 'demo.reparto', 'demo.reparto.2',
  ].map(login));

await request('/api/v1/me', { status: 401 });
const kitchenScope = await request('/api/v1/me', { token: kitchen });
assert.deepEqual(kitchenScope.globalRoles, []);
assert.deepEqual(kitchenScope.memberships.map(({ restaurantId, roles }) => ({ restaurantId, roles })), [
  { restaurantId: '101', roles: ['KITCHEN'] },
]);

const outside = await request('/orders/quote', {
  token: customer, status: 422,
  body: { ...cart, deliveryAddress: { ...cart.deliveryAddress, postalCode: '99999' } },
});
assert.equal(outside.code, 'order.outside-delivery-area');

const order = await createOrder(customer);
const detail = `/orders/${order.id}`;
await request(detail, { status: 401 });
await request(detail, { token: otherCustomer, status: 404 });
await act(order, otherKitchen, command(order, 'ACCEPT'), 404);
await act(order, customer, command(order, 'ACCEPT'), 403);
console.log(`Compra simulada #${order.id}: cobertura, reintento y aislamiento comprobados`);

const accepted = await act(order, kitchen, command(order, 'ACCEPT'));
assert.equal(accepted.stateOrder, 'IN_KITCHEN');
assert.equal(accepted.paymentStatus, 'CAPTURED');
assert.ok(accepted.deliveryAddress == null, 'Cocina no debe recibir la dirección');
const stale = await act(order, kitchen, command(order, 'MARK_READY'), 409);
assert.equal(stale.code, 'order.stale-version');

const assigned = await act(accepted, dispatch, command(accepted, 'ASSIGN', { riderId: 105 }));
assert.ok((await request(detail, { token: rider })).deliveryAddress == null,
  'El rider no debe recibir la dirección antes de aceptar');
const reassigned = await act(assigned, dispatch, command(assigned, 'ASSIGN', { riderId: 106 }));
await request(detail, { token: rider, status: 404 });
const acknowledged = await act(reassigned, otherRider, command(reassigned, 'ACKNOWLEDGE_ASSIGNMENT'));
await act(acknowledged, otherRider, command(acknowledged, 'PICK_UP'), 409);
const ready = await act(acknowledged, kitchen, command(acknowledged, 'MARK_READY'));
assert.equal(ready.stateOrder, 'READY');

const pickedUp = await act(ready, otherRider, command(ready, 'PICK_UP'));
assert.equal(pickedUp.stateOrder, 'ON_DELIVERY');
const deliver = command(pickedUp, 'DELIVER');
const delivered = await act(pickedUp, otherRider, deliver);
assert.equal(delivered.stateOrder, 'DELIVERED');
assert.equal((await act(pickedUp, otherRider, deliver)).version, delivered.version);
assert.equal((await request(detail, { token: customer })).stateOrder, 'DELIVERED');
console.log(`Entrega simulada #${order.id}: cocina, reasignación y entrega comprobadas`);

const secondOrder = await createOrder(customer);
const captured = await act(secondOrder, kitchen, command(secondOrder, 'ACCEPT'));
const cancelled = await act(captured, dispatch, command(captured, 'CANCEL', {
  reason: 'Cancelación para comprobar el reembolso simulado',
}));
assert.equal(cancelled.stateOrder, 'CANCELLED');
assert.equal(cancelled.paymentStatus, 'REFUND_PENDING');
const refunded = await act(cancelled, dispatch, command(cancelled, 'CONFIRM_REFUND'));
assert.equal(refunded.paymentStatus, 'REFUNDED');
assert.equal((await request(`/orders/${secondOrder.id}`, { token: customer })).paymentStatus, 'REFUNDED');
console.log(`Reembolso simulado #${secondOrder.id}: solicitud y confirmación comprobadas`);
