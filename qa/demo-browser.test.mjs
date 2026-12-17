import assert from 'node:assert/strict';
import { randomUUID } from 'node:crypto';
import { after, before, test } from 'node:test';
import { chromium } from 'playwright';

let browser;
before(async () => { browser = await chromium.launch(); });
after(async () => { await browser?.close(); });

async function localPage(testContext, options) {
  const page = await browser.newPage(options);
  testContext.after(() => page.close());
  page.setDefaultTimeout(10_000);
  await page.route(/https?:\/\/(?!localhost(?::\d+)?\/)/, (route) => route.abort());
  return page;
}

async function login(page, username) {
  await page.getByLabel('Usuario', { exact: true }).fill(username);
  await page.getByLabel('Contraseña', { exact: true }).fill('SoloDemo24!');
  await page.getByRole('button', { name: 'Entrar', exact: true }).click();
}

test('el panel exige sesión y la conserva al recargar', async (t) => {
  const page = await localPage(t);
  await page.goto('http://localhost:4200/dashboard');
  const loginHeading = page.getByRole('heading', { name: 'Iniciar sesión' });
  await loginHeading.waitFor();
  await login(page, 'demo.admin');

  const dashboard = page.getByRole('heading', { name: 'Vista general', exact: true });
  await dashboard.waitFor();
  await page.reload();
  await dashboard.waitFor();
  await page.getByRole('button', { name: 'Cerrar sesión' }).click();
  await loginHeading.waitFor();
});

test('una sede publica y retira un plato de su carta pública', async (t) => {
  const page = await localPage(t);
  await page.goto('http://localhost:4200/carta');
  await login(page, 'demo.carta');
  await page.getByRole('heading', { name: 'Carta por sede' }).waitFor();
  const site = page.getByRole('combobox', { name: 'Sede', exact: true });
  await site.getByRole('option', { name: 'Marea de Sal', exact: true }).waitFor({ state: 'attached' });
  assert.deepEqual(await site.locator('option').allTextContents(), ['Marea de Sal']);

  const dish = `Plato de QA ${randomUUID().slice(0, 8)}`;
  await page.getByLabel('Nombre (obligatorio)', { exact: true }).fill(dish);
  await page.getByLabel('Precio en euros (obligatorio)').fill('12,50');
  await page.getByLabel('Categoría (obligatoria)').selectOption({ label: 'Lonja atlántica' });
  await page.getByRole('checkbox', { name: 'Pescado', exact: true }).check();
  await page.getByRole('button', { name: 'Guardar borrador' }).click();
  const row = page.getByRole('listitem').filter({ has: page.getByRole('heading', { name: dish, exact: true }) });
  await row.getByText('Borrador', { exact: true }).waitFor();

  const menu = new URL('http://localhost:8080/api/v1/catalog/restaurants/102/menu');
  menu.search = new URLSearchParams({ postalCode: '11001', search: dish });
  async function publicItems() {
    const response = await page.request.get(menu.href, { timeout: 10_000 });
    assert.equal(response.status(), 200);
    return (await response.json()).items.map(({ name, priceMinor, allergens }) => ({ name, priceMinor, allergens }));
  }

  assert.deepEqual(await publicItems(), []);
  await row.getByRole('button', { name: /^Publicar:/ }).click();
  await row.getByText('Publicado', { exact: true }).waitFor();
  assert.deepEqual(await publicItems(), [{ name: dish, priceMinor: 1250, allergens: ['Pescado'] }]);
  await row.getByRole('button', { name: /^Marcar agotado:/ }).click();
  await row.getByText('Agotado', { exact: true }).waitFor();
  assert.deepEqual(await publicItems(), []);
});

test('el cliente compra desde la carta y recupera su pedido tras recargar', async (t) => {
  const page = await localPage(t, { viewport: { width: 390, height: 844 }, isMobile: true });
  await page.goto('http://localhost:4300');
  await page.getByLabel('Código postal de entrega').fill('41001');
  await page.getByRole('button', { name: 'Buscar', exact: true }).click();
  await page.getByRole('link', { name: /Bruma de Luna/ }).click();

  const dish = 'Arroz meloso de setas';
  const addDish = page.getByRole('button', { name: `Añadir ${dish} al carrito` });
  await addDish.click();
  await login(page, 'demo.catalogo');
  await addDish.click();
  await page.getByRole('button', { name: `Aumentar cantidad de ${dish}` }).waitFor();
  await page.getByRole('link', { name: 'Carrito', exact: true }).click();
  await page.getByLabel('Calle, número y piso').fill('Calle de prueba 12');
  await page.getByLabel('Localidad', { exact: true }).fill('Sevilla');
  await page.getByLabel('Código postal', { exact: true }).fill('41001');
  await page.getByRole('button', { name: 'Revisar pedido' }).click();
  await page.getByText('No se realizará ningún cargo.', { exact: false }).waitFor();
  await page.getByRole('button', { name: /^Confirmar pedido/ }).click();

  const order = page.getByRole('heading', { name: /^Pedido #\d+$/ });
  await order.waitFor();
  const orderId = await order.textContent();
  await page.getByText('Pago simulado autorizado', { exact: true }).waitFor();
  await page.reload();
  await page.getByRole('heading', { name: orderId, exact: true }).waitFor();
});
