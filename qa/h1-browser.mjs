import assert from 'node:assert/strict';
import { randomUUID } from 'node:crypto';
import { chromium } from 'playwright';

const api = 'http://127.0.0.1:8080';
const panelUrl = 'http://localhost:4200';
const customerUrl = 'http://localhost:4300';
const riderUrl = 'http://127.0.0.1:4400';
const password = 'SoloDemo24!';
const orderId = '201';
const site = '101';
const order = `/api/v1/orders/${orderId}`;
const offers = `${order}/offers`;
const pinPath = `${order}/delivery-pin`;
const activeAssignment = '/api/v1/rider/assignment';

async function request(path, { status = 200, method = 'GET', token, body } = {}) {
  const headers = { Accept: 'application/json' };
  if (token) headers.Authorization = `Bearer ${token}`;
  if (body !== undefined) headers['Content-Type'] = 'application/json';
  const response = await fetch(new URL(path, api), {
    method, headers, body: JSON.stringify(body), redirect: 'error',
    signal: AbortSignal.timeout(10_000),
  });
  assert.equal(response.status, status, `${method} ${path}: HTTP ${status} esperado`);
  return status === 204 ? null : response.json();
}

async function tokenFor(username) {
  const { token } = await request('/auth/login', {
    status: 201, method: 'POST', body: { username, password },
  });
  assert.ok(token, 'La cuenta sintética debe tener un token');
  return token;
}

async function openPage(browser, url, options) {
  const page = await browser.newPage(options);
  page.setDefaultTimeout(13_000);
  await page.route(/^https?:\/\/(?!localhost(?::\d+)?\/|127\.0\.0\.1(?::\d+)?\/)/,
    (route) => route.abort());
  await page.goto(url);
  return page;
}

async function login(page, username) {
  await page.getByLabel('Usuario', { exact: true }).fill(username);
  await page.getByLabel('Contraseña', { exact: true }).fill(password);
  await button(page, 'Entrar').click();
}

function button(scope, name) {
  return scope.getByRole('button', { name, exact: typeof name === 'string' });
}

async function clickAndExpect(page, target, path, status, method = 'POST') {
  const pending = page.waitForResponse((response) =>
    new URL(response.url()).pathname === path && response.request().method() === method);
  await target.click();
  const response = await pending;
  assert.equal(response.status(), status, `${method} ${path}: HTTP ${status} esperado`);
  return response;
}

const [client, other, kitchen, dispatcher, rider, loser] = await Promise.all([
  'demo.catalogo', 'demo.otrocliente', 'demo.cocina', 'demo.despacho',
  'demo.reparto', 'demo.reparto.2',
].map(tokenFor));
const mobile = { viewport: { width: 390, height: 844 }, isMobile: true };
const browser = await chromium.launch();
try {
  const kitchenPage = await openPage(browser, `${panelUrl}/operations/kitchen`);
  await login(kitchenPage, 'demo.cocina');
  await button(kitchenPage, /Pedido #201\b/).click();
  await clickAndExpect(kitchenPage, button(kitchenPage, 'Aceptar pedido'), `${order}/actions`, 200);
  await clickAndExpect(kitchenPage, button(kitchenPage, 'Marcar como listo'), `${order}/actions`, 200);
  assert.equal((await request(`${order}?view=KITCHEN`, { token: kitchen })).state, 'READY');
  console.log('OK: cocina acepta y marca listo el pedido.');

  const customerPage = await openPage(browser, `${customerUrl}/pedidos/${orderId}`, mobile);
  await login(customerPage, 'demo.catalogo');
  await customerPage.getByRole('heading', { name: `Pedido #${orderId}`, exact: true }).waitFor();
  const pinPanel = customerPage.locator('section').filter({
    has: customerPage.getByRole('heading', { name: 'PIN de recepción', exact: true }),
  });
  await pinPanel.getByText(/^Pendiente:/).waitFor();
  await request(pinPath, { token: client, status: 409 });

  const riderPage = await openPage(browser, `${riderUrl}/turno`, mobile);
  async function enterTurn() {
    await riderPage.getByLabel(/Bearer de prueba/).fill(rider);
    await button(riderPage, 'Entrar al turno local').click();
    await riderPage.getByRole('heading', { name: 'Tu turno' }).waitFor();
  }
  await enterTurn();
  await riderPage.getByLabel('Identificador de sede').fill(site);
  await clickAndExpect(riderPage, button(riderPage, 'Marcar disponible'), '/api/v1/rider/availability', 200, 'PUT');
  await request(`/api/v1/rider/availability?restaurantId=${site}`,
    { method: 'PUT', token: loser, body: { available: true } });
  const eligible = `/api/v1/dispatch/restaurants/${site}/eligible-riders`;
  assert.deepEqual((await request(eligible, { token: dispatcher })).items, [{ riderId: '105' }, { riderId: '106' }]);
  await request(eligible, { token: kitchen, status: 404 });

  const dispatchPage = await openPage(browser, `${panelUrl}/operations/dispatch`);
  await login(dispatchPage, 'demo.despacho');
  await button(dispatchPage, /Pedido #201\b/).click();
  for (const riderId of ['105', '106']) {
    await dispatchPage.getByLabel(/Rider elegible/).selectOption(riderId);
    await clickAndExpect(dispatchPage, button(dispatchPage, 'Enviar oferta'), offers, 201);
    await dispatchPage.getByText(`Oferta registrada para el rider #${riderId}: Pendiente.`, { exact: true }).waitFor();
  }
  const history = (await request(offers, { token: dispatcher })).items;
  assert.equal(history.length, 2);
  const [first, second] = ['105', '106'].map((id) => history.find((offer) => offer.riderId === id));
  assert.ok(first && second, 'El panel creó la oferta para cada rider elegido');
  const respond = (offer) => `/api/v1/rider/offers/${offer.offerId}/actions`;
  console.log('OK: despacho elige riders elegibles, emite ofertas y consulta el historial.');

  await riderPage.bringToFront();
  await button(riderPage, 'Actualizar ofertas').click();
  await clickAndExpect(riderPage, button(riderPage, `Aceptar pedido ${orderId}`), respond(first), 200);
  await request(respond(second), {
    method: 'POST', token: loser, status: 409,
    body: { action: 'ACCEPT', expectedVersion: second.version, requestId: randomUUID() },
  });
  const assignment = await request(activeAssignment, { token: rider });
  assert.equal(assignment.orderId, orderId);
  assert.ok(!('deliveryAddress' in assignment), 'El destino se oculta antes de recoger');
  const assignmentPath = `/api/v1/assignments/${assignment.assignmentId}`;
  await request(assignmentPath, { token: loser, status: 404 });
  await clickAndExpect(riderPage, button(riderPage, 'Confirmar recogida'), `${assignmentPath}/actions`, 200);
  await request(pinPath, { token: other, status: 404 });
  await request(pinPath, { token: rider, status: 403 });
  await riderPage.reload();
  await enterTurn();
  await riderPage.getByText('En reparto.', { exact: true }).waitFor();
  console.log('OK: un solo rider gana; recoge y recupera su encargo tras recargar.');

  await customerPage.bringToFront();
  await customerPage.waitForFunction(() => document.visibilityState === 'visible');
  await button(customerPage, 'Actualizar estado').click();
  const pinResponse = await clickAndExpect(customerPage, button(pinPanel, 'Ver PIN'), pinPath, 200, 'GET');
  assert.equal(pinResponse.headers()['cache-control'], 'no-store');
  const pinDigits = pinPanel.getByText(/^\s*[0-9]{6}\s*$/);
  await pinDigits.waitFor();
  const pin = (await pinDigits.textContent()).trim();

  await riderPage.bringToFront();
  let lostCommand;
  await riderPage.route(`**${assignmentPath}/actions`, async (route) => {
    lostCommand = route.request().postData();
    const response = await route.fetch();
    assert.equal(response.status(), 200);
    await route.abort();
  }, { times: 1 });
  await riderPage.getByLabel('PIN del cliente', { exact: true }).fill(pin);
  await button(riderPage, 'Confirmar entrega').click();
  const retry = await clickAndExpect(riderPage, button(riderPage, 'Reintentar acción del encargo'),
    `${assignmentPath}/actions`, 200);
  assert.ok(lostCommand && retry.request().postData() === lostCommand, 'El reenvío conserva el comando');
  await riderPage.getByText('Entrega confirmada.', { exact: true }).waitFor();
  await request(activeAssignment, { token: rider, status: 204 });
  await request(pinPath, { token: client, status: 409 });
  await customerPage.bringToFront();
  await button(customerPage, 'Actualizar estado').click();
  await pinPanel.getByText('El PIN no está disponible para este pedido.', { exact: true }).waitFor();
  assert.equal(await pinDigits.count(), 0, 'El PIN deja de mostrarse');
  assert.equal((await request(`/orders/${orderId}`, { token: client })).stateOrder, 'DELIVERED');
  console.log('OK: entrega única, recibo recuperable y PIN retirado; el cliente ve entregado.');
} finally {
  await browser.close();
}
