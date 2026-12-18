import { registerLocaleData } from '@angular/common';
import localeEs from '@angular/common/locales/es';
import { provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { LOCALE_ID } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { provideIonicAngular } from '@ionic/angular/provide';
import { firstValueFrom } from 'rxjs';
import exchanges from '../../../../../contracts/fixtures/http.json';
import type { components } from '../../../../../contracts/generated/api-v1';
import { customerAuthInterceptor } from '../../core/auth/customer-auth';
import { CustomerSession } from '../../core/auth/customer-session';
import { API_BASE_URL } from '../../core/config/api-base-url';
import type { Checkout, Quote, VerifiedAddress } from './checkout-v1.api';
import { CheckoutV1Page } from './checkout-v1.page';

registerLocaleData(localeEs);

function body<T>(name: string): T {
  const result = exchanges.find((exchange) => exchange.name === name)?.response.body;
  if (!result) throw new Error(`Fixture no encontrada: ${name}`);
  return result as T;
}

const address = body<VerifiedAddress>('address-verified');
const quote = body<Quote>('quote');
const pending = body<Extract<Checkout, { status: 'PENDING_PAYMENT' }>>('checkout-start');
const me = {
  userId: '871',
  globalRoles: ['CLIENT'],
  permissions: ['checkout:write'],
  memberships: [],
} satisfies components['schemas']['Me'];
const base = '/test-api';
const api = `${base}/v1`;
const attemptUrl = `${api}/checkouts/${pending.checkoutId}`;
const storageKey = `luxury-delivery.checkout-v1:${api}:${me.userId}`;
const cart = {
  revision: 'd0855e97-ce69-4d97-bab5-2fa120afde13',
  restaurantId: 10,
  restaurantName: 'Restaurante de pruebas',
  postalCode: '00000',
  items: [{ productId: 42, name: 'Bol de pruebas', quantity: 2, available: true }],
};

describe('checkout v1 por HTTP', () => {
  let http: HttpTestingController;
  let fixture: ComponentFixture<CheckoutV1Page>;
  let page: HTMLElement;

  beforeEach(async () => {
    localStorage.clear();
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(withInterceptors([customerAuthInterceptor])),
        provideHttpClientTesting(),
        provideRouter([]),
        provideIonicAngular({ animated: false }),
        { provide: API_BASE_URL, useValue: base },
        { provide: LOCALE_ID, useValue: 'es-ES' },
      ],
    });
    http = TestBed.inject(HttpTestingController);
    await login('cliente-prueba');
  });

  afterEach(() => {
    try {
      http.verify();
    } finally {
      TestBed.resetTestingModule();
      localStorage.clear();
    }
  });

  async function login(username: string) {
    const request = firstValueFrom(TestBed.inject(CustomerSession).login(username, 'ficticia'));
    http.expectOne({ method: 'POST', url: `${base}/auth/session/customer/login` }).flush({
      accessToken: `token-${username}`,
      expiresAt: '2035-01-01T00:00:00Z',
      profile: { username, roles: ['CLIENT'] },
    });
    await request;
  }

  function request(method: string, url: string, username = 'cliente-prueba') {
    const result = http.expectOne({ method, url });
    expect(result.request.headers.get('Authorization')).toBe(`Bearer token-${username}`);
    return result;
  }

  async function render() {
    // HttpTestingController does not register follow-up promises as Angular pending tasks.
    await new Promise<void>((resolve) => setTimeout(resolve, 0));
    await fixture.whenStable();
  }

  async function enter() {
    fixture = TestBed.createComponent(CheckoutV1Page);
    page = fixture.nativeElement;
    fixture.componentInstance.ionViewWillEnter();
    request('GET', `${api}/me`).flush(me);
    await render();
  }

  function button(label: string) {
    const match = [...page.querySelectorAll('button')].find((item) =>
      item.textContent?.includes(label),
    );
    if (!match) throw new Error(`Botón no encontrado: ${label}`);
    return match;
  }

  async function enterWithCart() {
    await enter();
    request('GET', `${base}/cart`).flush(cart);
    await render();
  }

  async function verify(fixtureName: string, action: string, basket = cart) {
    button(action).click();
    request('GET', `${base}/cart`).flush(basket);
    await render();
    const verification = request('POST', `${api}/addresses`);
    expect(verification.request.body).toEqual({ fixture: fixtureName });
    return verification;
  }

  async function showQuote(
    action = 'Verificar y cotizar',
    fixtureName = 'INSIDE',
    response = quote,
    basket = cart,
  ) {
    (await verify(fixtureName, action, basket)).flush(address, {
      status: 201,
      statusText: 'Created',
    });
    await render();
    const quotation = request('POST', `${api}/quotes`);
    expect(quotation.request.body).toEqual({
      addressId: address.addressId,
      cartRevision: basket.revision,
    });
    quotation.flush(
      { ...response, cartRevision: basket.revision },
      { status: 201, statusText: 'Created' },
    );
    await render();
  }

  it('lee la cesta persistida y reenvía el mismo inicio tras un doble toque y una respuesta perdida', async () => {
    await enterWithCart();
    await showQuote();
    expect(page.textContent).toContain('2 × Bol de pruebas');
    expect(page.textContent).toMatch(/24,30\s?€/);

    const start = button('Iniciar intento');
    start.click();
    start.click();
    const creation = request('POST', `${api}/checkouts`);
    const key = creation.request.headers.get('Idempotency-Key');
    expect(key).toMatch(/^[a-f0-9-]{36}$/);
    const payload = { quoteId: quote.quoteId, cartRevision: cart.revision };
    expect(creation.request.body).toEqual(payload);
    expect(JSON.parse(localStorage.getItem(storageKey)!)).toEqual({ key, request: payload });
    creation.error(new ProgressEvent('network-error'));
    await render();

    fixture.destroy();
    await enter();
    await render();
    http.expectNone(`${api}/checkouts`);
    button('Recuperar intento').click();
    const replay = request('POST', `${api}/checkouts`);
    expect(replay.request.headers.get('Idempotency-Key')).toBe(key);
    expect(replay.request.body).toEqual(payload);
    replay.flush(pending);
    await render();
    request('GET', attemptUrl).flush(pending);
    await render();
    expect(JSON.parse(localStorage.getItem(storageKey)!)).toEqual({
      checkoutId: pending.checkoutId,
      cartRevision: cart.revision,
    });
    expect(page.textContent).toContain('Pago pendiente de verificación');
    expect(page.querySelector(`a[href="${pending.paymentUrl}"]`)).toBeNull();
  });

  it('recupera solo por GET y distingue el estado verificado de cualquier retorno del navegador', async () => {
    localStorage.setItem(storageKey, JSON.stringify({ checkoutId: pending.checkoutId }));
    history.replaceState(null, '', '/carrito/compra-v1?payment=success');
    try {
      await enter();
      request('GET', attemptUrl).flush(pending);
      await render();
      expect(page.textContent).toContain('Pago pendiente de verificación');
      expect(page.textContent).not.toContain('Pedido #');
      expect(page.querySelector('a[href="/pedidos/201"]')).toBeNull();

      button('Consultar estado').click();
      request('GET', attemptUrl).flush(body<Checkout>('checkout-paid'));
      await render();
      expect(page.textContent).toContain('Pedido #201 confirmado');
      expect(page.querySelector('a[href="/pedidos/201"]')?.textContent?.trim()).toBe('Ver pedido');
      http.expectNone({ method: 'POST', url: `${api}/checkouts` });
    } finally {
      history.replaceState(null, '', '/');
    }
  });

  it.each([409, 201])(
    'respeta el intento guardado por otra pestaña ante un %i tardío',
    async (status) => {
      await enterWithCart();
      await showQuote();
      button('Iniciar intento').click();
      const start = request('POST', `${api}/checkouts`);
      const otherCheckout = { ...pending, checkoutId: '00000000-0000-4000-8000-000000000007' };
      const stored = JSON.stringify({
        checkoutId: otherCheckout.checkoutId,
        cartRevision: cart.revision,
      });
      localStorage.setItem(storageKey, stored);

      if (status === 409) {
        start.flush({ code: 'checkout.revision-in-use' }, { status, statusText: 'Conflict' });
      } else {
        start.flush(pending, { status, statusText: 'Created' });
      }
      await render();

      expect(localStorage.getItem(storageKey)).toBe(stored);
      http.expectNone(attemptUrl);
      request('GET', `${api}/checkouts/${otherCheckout.checkoutId}`).flush(otherCheckout);
      await render();
      expect(page.textContent).toContain(otherCheckout.checkoutId);
      expect(page.textContent).toContain('Pago pendiente de verificación');
    },
  );

  it.each(['clave', 'revisión'])(
    'conserva un inicio incierto si otra pestaña cambió la %s',
    async (field) => {
      await enterWithCart();
      await showQuote();
      button('Iniciar intento').click();
      const start = request('POST', `${api}/checkouts`);
      const otherStart = {
        key:
          field === 'clave'
            ? '00000000-0000-4000-8000-000000000008'
            : start.request.headers.get('Idempotency-Key'),
        request: {
          quoteId: quote.quoteId,
          cartRevision:
            field === 'revisión' ? 'd0855e97-ce69-4d97-bab5-2fa120afde14' : cart.revision,
        },
      };
      const stored = JSON.stringify(otherStart);
      localStorage.setItem(storageKey, stored);
      start.flush({ code: 'checkout.revision-in-use' }, { status: 409, statusText: 'Conflict' });
      await render();

      expect(localStorage.getItem(storageKey)).toBe(stored);
      http.expectNone(`${api}/checkouts`);
      button('Recuperar intento').click();
      const retry = request('POST', `${api}/checkouts`);
      expect(retry.request.headers.get('Idempotency-Key')).toBe(otherStart.key);
      expect(retry.request.body).toEqual(otherStart.request);
      retry.error(new ProgressEvent('network-error'));
      await render();
      expect(localStorage.getItem(storageKey)).toBe(stored);
    },
  );

  it.each([
    [
      'EXPIRED',
      { status: 'EXPIRED', paymentStatus: 'EXPIRED' },
      'El intento caducó sin pago confirmado',
    ],
    ['FAILED', { status: 'FAILED', paymentStatus: 'FAILED' }, 'El pago falló'],
    ['cargo tardío', body<Checkout>('checkout-late-charge'), 'Reembolso pendiente'],
  ])('muestra %s según la respuesta del servidor', async (_label, status, message) => {
    localStorage.setItem(storageKey, JSON.stringify({ checkoutId: pending.checkoutId }));
    await enter();
    request('GET', attemptUrl).flush({ ...pending, ...status, checkoutId: pending.checkoutId });
    await render();
    expect(page.textContent).toContain(message);
    expect(page.textContent).not.toContain('Pedido #');
  });

  it('conserva el reembolso pendiente y solo prepara otra compra para otra revisión', async () => {
    const late = body<Extract<Checkout, { status: 'CLOSED_UNFULFILLED' }>>('checkout-late-charge');
    const lateUrl = `${api}/checkouts/${late.checkoutId}`;
    localStorage.setItem(
      storageKey,
      JSON.stringify({ checkoutId: late.checkoutId, cartRevision: cart.revision }),
    );
    await enter();
    request('GET', lateUrl).flush(late);
    await render();
    expect(page.textContent).toContain('Reembolso pendiente');

    button('Revisar cesta para otra compra').click();
    request('GET', `${base}/cart`).flush(cart);
    await render();
    expect(page.textContent).toContain('Cambia la cesta');
    expect(page.textContent).toContain('Reembolso pendiente');
    expect(page.textContent).not.toContain('Verificar y cotizar');
    http.expectNone({ method: 'POST', url: `${api}/checkouts` });

    const newCart = { ...cart, revision: 'd0855e97-ce69-4d97-bab5-2fa120afde14' };
    button('Revisar cesta para otra compra').click();
    request('GET', `${base}/cart`).flush(newCart);
    await render();
    await showQuote('Verificar y cotizar', 'INSIDE', quote, newCart);
    button('Iniciar intento').click();
    const start = request('POST', `${api}/checkouts`);
    const key = start.request.headers.get('Idempotency-Key');
    expect(start.request.body).toEqual({ quoteId: quote.quoteId, cartRevision: newCart.revision });
    start.error(new ProgressEvent('network-error'));
    await render();

    fixture.destroy();
    await enter();
    button(`Consultar reembolso ${late.checkoutId}`).click();
    request('GET', lateUrl).flush({ ...late, refundStatus: 'REFUNDED' });
    await render();
    expect(page.textContent).toContain('Reembolso confirmado');
    button('Recuperar intento').click();
    const retry = request('POST', `${api}/checkouts`);
    expect(retry.request.headers.get('Idempotency-Key')).toBe(key);
    expect(retry.request.body).toEqual(start.request.body);
    retry.flush(pending);
    await render();
    request('GET', attemptUrl).flush(pending);
    await render();
    expect(page.textContent).toContain('Pago pendiente de verificación');
  });

  it('conserva un cargo guardado sin revisión cuando la API bloquea repetir la cesta', async () => {
    const late = body<Extract<Checkout, { status: 'CLOSED_UNFULFILLED' }>>('checkout-late-charge');
    const lateUrl = `${api}/checkouts/${late.checkoutId}`;
    localStorage.setItem(storageKey, JSON.stringify({ checkoutId: late.checkoutId }));
    await enter();
    request('GET', lateUrl).flush(late);
    await render();
    button('Revisar cesta para otra compra').click();
    request('GET', `${base}/cart`).flush(cart);
    await render();
    await showQuote();
    button('Iniciar intento').click();
    request('POST', `${api}/checkouts`).flush(
      { code: 'checkout.revision-in-use' },
      { status: 409, statusText: 'Conflict' },
    );
    await render();
    expect(page.textContent).toContain('Ya existe un intento para esta revisión');
    expect(page.textContent).not.toContain('Recuperar intento');

    fixture.destroy();
    await enter();
    request('GET', `${base}/cart`).flush(cart);
    await render();
    button(`Consultar reembolso ${late.checkoutId}`).click();
    request('GET', lateUrl).flush(late);
    await render();
    expect(page.textContent).toContain('Reembolso pendiente');
  });

  it('mantiene el intento de la primera cuenta fuera de la segunda y no confirma un 404', async () => {
    localStorage.setItem(storageKey, JSON.stringify({ checkoutId: pending.checkoutId }));
    await enter();
    request('GET', attemptUrl).flush(
      { code: 'checkout.not-found', detail: 'No se ha encontrado el intento.' },
      { status: 404, statusText: 'Not Found' },
    );
    await render();
    expect(page.textContent).toContain('No se ha encontrado el intento.');
    expect(page.textContent).not.toContain('Pedido #');
    expect(localStorage.getItem(storageKey)).not.toBeNull();

    await login('otra-cuenta');
    await render();
    expect(page.textContent).not.toContain(pending.checkoutId);
    fixture.componentInstance.ionViewWillEnter();
    request('GET', `${api}/me`, 'otra-cuenta').flush({ ...me, userId: '872' });
    await render();
    request('GET', `${base}/cart`, 'otra-cuenta').flush(cart);
    await render();
    http.expectNone(attemptUrl);
    expect(page.textContent).toContain('Verificar y cotizar');
    expect(localStorage.getItem(storageKey)).not.toBeNull();
  });

  it('conserva la cesta fuera de cobertura, permite elegir un candidato y exige recotizar un cambio', async () => {
    await enterWithCart();
    const selector = page.querySelector<HTMLSelectElement>('select')!;
    selector.value = 'OUTSIDE';
    selector.dispatchEvent(new Event('change'));
    (await verify('OUTSIDE', 'Verificar y cotizar')).flush(address);
    await render();
    request('POST', `${api}/quotes`).flush(
      { code: 'coverage.outside-zone', detail: 'Dirección fuera de cobertura.' },
      { status: 422, statusText: 'Unprocessable Content' },
    );
    await render();
    expect(page.textContent).toContain('Dirección fuera de cobertura');
    expect(page.textContent).toContain('2 × Bol de pruebas');
    expect(page.textContent).not.toContain('Iniciar intento');

    selector.value = 'AMBIGUOUS';
    selector.dispatchEvent(new Event('change'));
    (await verify('AMBIGUOUS', 'Verificar y cotizar')).flush(
      body<components['schemas']['AddressVerificationProblem']>('address-ambiguous'),
      { status: 422, statusText: 'Unprocessable Content' },
    );
    await render();
    await showQuote('Calle de Prueba 2', 'EDGE');
    expect(selector.value).toBe('EDGE');
    button('Iniciar intento').click();
    request('POST', `${api}/checkouts`).flush(
      { code: 'quote.changed', detail: 'La tarifa ha cambiado. Revisa la cotización.' },
      { status: 409, statusText: 'Conflict' },
    );
    await render();
    expect(localStorage.getItem(storageKey)).toBeNull();
    expect(page.textContent).not.toContain('Iniciar intento');
    await showQuote('Verificar y cotizar', 'EDGE', {
      ...quote,
      totals: { ...quote.totals, totalMinor: 2580, deliveryFeeMinor: 400 },
    });
    expect(page.textContent).toMatch(/Antes 24,30\s?€;\s+ahora 25,80\s?€/);
    http.expectNone({ method: 'POST', url: `${api}/checkouts` });
  });
});
