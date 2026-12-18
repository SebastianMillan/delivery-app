import { provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { ActivatedRoute, convertToParamMap, provideRouter } from '@angular/router';
import { provideIonicAngular } from '@ionic/angular/provide';
import { BehaviorSubject, firstValueFrom } from 'rxjs';
import { vi } from 'vitest';
import exchanges from '../../../../../contracts/fixtures/http.json';
import type { components } from '../../../../../contracts/generated/api-v1';
import { customerAuthInterceptor } from '../../core/auth/customer-auth';
import { CustomerSession } from '../../core/auth/customer-session';
import { API_BASE_URL } from '../../core/config/api-base-url';
import type { OrderDetails } from './customer-orders';
import { OrdersPage } from './orders.page';

const base = '/test-api';
const orderUrl = `${base}/orders/201`;
const pinUrl = `${base}/v1/orders/201/delivery-pin`;
const pinFixture = exchanges.find((exchange) => exchange.name === 'client-pin')!.response
  .body as components['schemas']['DeliveryPin'];
const order: OrderDetails = {
  id: 201,
  stateOrder: 'ON_DELIVERY',
  dateTime: '2030-01-15T12:01:00Z',
  restaurantName: 'Restaurante de pruebas',
  total: 14.5,
  currency: 'EUR',
  estimatedFrom: null,
  estimatedUntil: null,
  incidentOpen: false,
  deliveryAddress: null,
  paymentStatus: 'CAPTURED',
  orderlineDTOList: [],
};

describe('PIN del pedido propio', () => {
  let http: HttpTestingController;
  let fixture: ComponentFixture<OrdersPage>;
  let page: HTMLElement;
  let params: BehaviorSubject<ReturnType<typeof convertToParamMap>>;

  beforeEach(() => {
    vi.useFakeTimers({ toFake: ['Date', 'setInterval', 'clearInterval'] });
    vi.setSystemTime(new Date('2030-01-15T12:50:00Z'));
  });

  afterEach(() => {
    try {
      http?.verify();
    } finally {
      TestBed.resetTestingModule();
      vi.useRealTimers();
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

  async function enter(deliveryPin = true) {
    params = new BehaviorSubject(convertToParamMap({ id: '201' }));
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(withInterceptors([customerAuthInterceptor])),
        provideHttpClientTesting(),
        provideRouter([]),
        provideIonicAngular({ animated: false }),
        { provide: API_BASE_URL, useValue: base },
        {
          provide: ActivatedRoute,
          useValue: {
            paramMap: params,
            snapshot: { paramMap: params.value, data: { deliveryPin } },
          },
        },
      ],
    });
    http = TestBed.inject(HttpTestingController);
    await login('cliente');
    fixture = TestBed.createComponent(OrdersPage);
    page = fixture.nativeElement;
    fixture.componentInstance.ionViewWillEnter();
    // Resources remain pending until the test supplies the HTTP response.
    TestBed.tick();
  }

  function button(label: string) {
    const match = [...page.querySelectorAll('button')].find(
      (item) => item.textContent?.trim() === label,
    );
    if (!match) throw new Error(`Botón no encontrado: ${label}`);
    return match;
  }

  function reveal() {
    button('Ver PIN').click();
    TestBed.tick();
    const request = http.expectOne({ method: 'GET', url: pinUrl });
    expect(request.request.headers.get('Authorization')).toBe('Bearer token-cliente');
    expect(request.request.cache).toBe('no-store');
    return request;
  }

  it('solo consulta tras confirmarse el reparto y preserva los seis dígitos en memoria hasta el vencimiento', async () => {
    await enter();
    http.expectOne(orderUrl).flush({ ...order, stateOrder: 'READY' });
    await fixture.whenStable();
    expect(page.textContent).toContain('Pendiente:');
    http.expectNone(pinUrl);
    button('Actualizar estado').click();
    TestBed.tick();
    http.expectOne(orderUrl).flush(order);
    await fixture.whenStable();

    const expiresAt = new Date(Date.now() + 1000).toISOString();
    reveal().flush({ ...pinFixture, expiresAt });
    await fixture.whenStable();
    expect(page.textContent).toContain(pinFixture.pin);
    expect(JSON.stringify(localStorage)).not.toContain(pinFixture.pin);
    expect(JSON.stringify(sessionStorage)).not.toContain(pinFixture.pin);
    expect(location.href).not.toContain(pinFixture.pin);

    await vi.advanceTimersByTimeAsync(1000);
    await fixture.whenStable();
    expect(page.textContent).not.toContain(pinFixture.pin);
    expect(page.textContent).toContain('El PIN ha caducado.');
  });

  it('vuelve a consultar tras un 409 y retira el PIN si el servidor revoca el permiso', async () => {
    await enter();
    http.expectOne(orderUrl).flush(order);
    await fixture.whenStable();
    reveal().flush({ code: 'delivery.pin-unavailable' }, { status: 409, statusText: 'Conflict' });
    await fixture.whenStable();
    expect(page.textContent).toContain('El PIN no está disponible.');

    button('Volver a consultar').click();
    TestBed.tick();
    http.expectOne(pinUrl).flush(pinFixture);
    await fixture.whenStable();
    expect(page.textContent).toContain(pinFixture.pin);

    await vi.advanceTimersByTimeAsync(10_000);
    TestBed.tick();
    http.expectOne(pinUrl).flush(null, { status: 403, statusText: 'Forbidden' });
    http.expectOne(orderUrl).flush(order);
    await fixture.whenStable();
    expect(page.textContent).not.toContain(pinFixture.pin);
    expect(page.textContent).toContain('El PIN no está disponible.');
  });

  it('retira el PIN al completar el pedido y cancela las reconsultas', async () => {
    await enter();
    http.expectOne(orderUrl).flush(order);
    await fixture.whenStable();
    reveal().flush(pinFixture);
    await fixture.whenStable();

    await vi.advanceTimersByTimeAsync(10_000);
    TestBed.tick();
    const refresh = http.expectOne(pinUrl);
    http.expectOne(orderUrl).flush({ ...order, stateOrder: 'DELIVERED' });
    await fixture.whenStable();
    expect(refresh.cancelled).toBe(true);
    expect(page.textContent).not.toContain(pinFixture.pin);
    expect(page.textContent).toContain('Entregado');
  });

  it('retira el PIN al ocultarlo, salir del detalle o cambiar de cuenta', async () => {
    await enter();
    http.expectOne(orderUrl).flush(order);
    await fixture.whenStable();
    reveal().flush(pinFixture);
    await fixture.whenStable();
    button('Ocultar PIN').click();
    await fixture.whenStable();
    expect(page.textContent).not.toContain(pinFixture.pin);

    const pending = reveal();
    fixture.componentInstance.ionViewWillLeave();
    await fixture.whenStable();
    expect(pending.cancelled).toBe(true);
    fixture.componentInstance.ionViewWillEnter();
    TestBed.tick();
    http.expectOne(orderUrl).flush(order);
    await fixture.whenStable();
    http.expectNone(pinUrl);

    reveal().flush(pinFixture);
    await fixture.whenStable();
    fixture.changeDetectorRef.detach();
    fixture.componentInstance.ionViewWillLeave();
    expect(page.textContent).not.toContain(pinFixture.pin);
    fixture.changeDetectorRef.reattach();
    fixture.componentInstance.ionViewWillEnter();
    TestBed.tick();
    http.expectOne(orderUrl).flush(order);
    await fixture.whenStable();

    reveal().flush(pinFixture);
    await fixture.whenStable();
    await login('otra-cuenta');
    TestBed.tick();
    expect(page.textContent).not.toContain(pinFixture.pin);
    http.expectNone(pinUrl);
    http.expectOne(orderUrl).flush(null, { status: 404, statusText: 'Not Found' });
    await fixture.whenStable();
    expect(page.textContent).toContain('No encontramos ese pedido');
  });

  it('no ofrece el PIN en la configuración normal', async () => {
    await enter(false);
    http.expectOne(orderUrl).flush(order);
    await fixture.whenStable();
    expect(page.textContent).not.toContain('PIN de recepción');
    http.expectNone(pinUrl);
  });

  it('cancela una consulta pendiente al abrir otro pedido en la misma vista', async () => {
    await enter();
    http.expectOne(orderUrl).flush(order);
    await fixture.whenStable();
    const pending = reveal();
    params.next(convertToParamMap({ id: '202' }));
    TestBed.tick();
    expect(pending.cancelled).toBe(true);
    http.expectOne(`${base}/orders/202`).flush({ ...order, id: 202 });
    await fixture.whenStable();
    expect(page.textContent).not.toContain(pinFixture.pin);
    expect(button('Ver PIN')).toBeTruthy();
    http.expectNone(`${base}/v1/orders/202/delivery-pin`);
  });
});
