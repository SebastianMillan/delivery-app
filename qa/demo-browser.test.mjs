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
