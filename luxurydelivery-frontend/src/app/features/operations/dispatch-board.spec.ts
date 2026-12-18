import {
  HttpBackend, HttpErrorResponse, HttpRequest, HttpResponse, provideHttpClient, withInterceptors,
} from '@angular/common/http';
import { TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { firstValueFrom, of, Subject, throwError } from 'rxjs';
import { routes } from '../../app.routes';
import { authInterceptor } from '../../core/interceptors/auth-interceptor';
import { errorInterceptor } from '../../core/interceptors/error-interceptor';
import { Auth } from '../../core/services/auth';
import { API_BASE_URL } from '../../core/tokens/api-base-url.token';
import { operationsKitchenRoutes } from './operations-kitchen.routes.enabled';
import { CreateOffer, DispatchOffer, DispatchOrder } from './services/dispatch-api';
import { EventSourceDouble } from './testing/event-source-double.spec';

const route = '/operations/dispatch';
const orders = '/api/v1/orders';
const orderId = '9007199254740993';
const riderId = '9007199254740995';
const orderUrl = `${orders}/${orderId}`;
const offersUrl = `${orderUrl}/offers`;
const ridersUrl = '/api/v1/dispatch/restaurants/101/eligible-riders';
const fixture: DispatchOrder = {
  view: 'DISPATCH', restaurantId: '101', orderId, version: 3, state: 'READY',
  availableActions: [], dispatchStatus: 'UNASSIGNED', createdAt: '2030-01-21T11:50:00Z',
};

describe('Despacho conectado a v1', () => {
  let harness: RouterTestingHarness;
  let sources: EventSourceDouble[];
  let requests: HttpRequest<unknown>[];
  let current: DispatchOrder;
  let offer: DispatchOffer | null;
  let queueStatus: number;
  let detailStatus: number;
  let writeStatus: number;
  let ridersStatus: number;
  let detailResponse: Subject<HttpResponse<unknown>> | undefined;

  beforeEach(() => {
    sources = EventSourceDouble.install();
    requests = [];
    current = { ...fixture };
    offer = null;
    queueStatus = detailStatus = ridersStatus = 200;
    writeStatus = 201;
    detailResponse = undefined;
  });

  function handle(request: HttpRequest<unknown>) {
    requests.push(request);
    const respond = (body: unknown) => of(new HttpResponse({ body }));
    const fail = (status: number) => throwError(() => new HttpErrorResponse({ status }));
    const page = Number(request.params.get('page'));

    switch (request.url) {
      case '/api/auth/session/refresh':
        return fail(401);
      case '/api/auth/session/login':
        return respond({
          accessToken: 'dispatch-fixture', expiresAt: '2099-01-01T00:00:00Z',
          profile: { username: 'fixture', roles: ['EMPLOYEE'] },
        });
      case '/api/v1/me':
        return respond({
          permissions: ['platform:admin', 'dispatch:write'],
          memberships: [
            { restaurantId: '101', roles: ['DISPATCHER'], permissions: ['orders:read', 'dispatch:write'] },
            { restaurantId: '102', roles: ['RESTAURANT_ADMIN'], permissions: ['orders:read'] },
            { restaurantId: '103', roles: ['KITCHEN'], permissions: ['orders:read', 'orders:kitchen'] },
          ],
        });
      case '/api/restaurant/101':
      case '/api/restaurant/102':
        return respond({ name: `Sede ${request.url.slice(-3)}` });
      case orders:
        expect(request.params.get('view')).toBe('DISPATCH');
        expect(request.headers.get('Authorization')).toBe('Bearer dispatch-fixture');
        if (queueStatus !== 200) return fail(queueStatus);
        return respond({
          items: page === 0 ? [
            { ...current, restaurantId: request.params.get('restaurantId') },
            { ...current, restaurantId: '103', orderId: '301' },
          ] : [],
          page, size: 20, hasNext: page === 0,
        });
      case orderUrl:
        expect(request.params.get('view')).toBe('DISPATCH');
        if (detailStatus !== 200) return fail(detailStatus);
        return detailResponse ?? respond(current);
      case ridersUrl:
        if (ridersStatus !== 200) return fail(ridersStatus);
        return respond({ items: page ? [{ riderId }] : [], page, size: 20, hasNext: page === 0 });
      case offersUrl:
        if (request.method === 'GET') return respond({ items: offer ? [offer] : [], page, size: 20, hasNext: false });
        if (writeStatus !== 201 && writeStatus !== 200) return fail(writeStatus);
        offer = {
          offerId: '9a2c2a87-83ea-4d4a-a0e3-48a2496ec770', orderId, riderId, restaurantId: '101',
          status: 'PENDING', version: 1, expiresAt: '2030-01-21T12:04:00Z',
        };
        return respond(offer);
      default:
        throw new Error(`Petición inesperada: ${request.method} ${request.url}`);
    }
  }

  async function open(authenticated = true, enabled = true): Promise<void> {
    TestBed.configureTestingModule({
      providers: [
        provideRouter(enabled ? [...operationsKitchenRoutes, ...routes] : routes),
        provideHttpClient(withInterceptors([errorInterceptor, authInterceptor])),
        { provide: API_BASE_URL, useValue: '/api' },
        { provide: HttpBackend, useValue: { handle } },
      ],
    });
    if (authenticated) await firstValueFrom(TestBed.inject(Auth).login('fixture', 'fixture'));
    harness = await RouterTestingHarness.create(route);
    harness.fixture.autoDetectChanges();
    await render();
  }

  async function render(): Promise<void> {
    harness.detectChanges();
    await harness.fixture.whenStable();
    harness.detectChanges();
  }

  function text(): string {
    return harness.routeNativeElement!.textContent ?? '';
  }

  function button(label: string, parent = harness.routeNativeElement!): HTMLButtonElement {
    const control = Array.from(parent.querySelectorAll('button'))
      .find((element) => element.textContent?.trim().startsWith(label));
    expect(control).withContext(label).toBeDefined();
    return control!;
  }

  async function click(label: string, parent?: HTMLElement): Promise<void> {
    button(label, parent).click();
    await render();
  }

  function pagination(label: string): HTMLElement {
    return harness.routeNativeElement!.querySelector(`nav[aria-label="${label}"]`)!;
  }

  function siteSelect(): HTMLSelectElement {
    return harness.routeNativeElement!.querySelector('#dispatch-site')!;
  }

  function selectReader(): void {
    const site = siteSelect();
    site.value = '102';
    site.dispatchEvent(new Event('change'));
  }

  function chooseRider(): void {
    const select = harness.routeNativeElement!.querySelector<HTMLSelectElement>('#dispatch-rider')!;
    expect(Array.from(select.options, ({ value }) => value)).toEqual(['', riderId]);
    select.value = riderId;
  }

  function commands(): CreateOffer[] {
    return requests.filter(({ method, url }) => method === 'POST' && url === offersUrl)
      .map(({ body }) => body as CreateOffer);
  }

  it('no registra despacho fuera de la configuración opt-in', async () => {
    await open(false, false);
    expect(TestBed.inject(Router).url).toBe('/login?returnUrl=%2Fdashboard');
    expect(sources).toEqual([]);
  });

  it('protege la ruta con la sesión del panel', async () => {
    await open(false);
    expect(TestBed.inject(Router).url).toBe('/login?returnUrl=%2Foperations%2Fdispatch');
    expect(requests.map(({ url }) => url)).toEqual(['/api/auth/session/refresh']);
    expect(sources).toEqual([]);
  });

  it('acota por sede y nunca consulta riders ni historial para un lector, aunque el detalle anuncie CREATE_OFFER', async () => {
    await open();
    expect(Array.from(siteSelect().options, ({ value }) => value)).toEqual(['101', '102']);
    expect(text()).not.toContain('Pedido #301');
    selectReader();
    await render();
    await click(`Pedido #${orderId}`);
    expect(text()).toContain('No se pudo cargar el detalle del pedido en esta sede.');
    current = { ...current, restaurantId: '102', availableActions: ['CREATE_OFFER'] };
    await click('Actualizar tablero');
    expect(text()).toContain('Solo lectura');
    expect(text()).toContain('Versión 3');
    expect(text()).not.toContain('Historial de ofertas');
    expect(text()).not.toContain('Enviar oferta');
    expect(requests.some(({ url }) => url === offersUrl || url === ridersUrl)).toBeFalse();
    expect(requests.filter(({ url }) => url === orders).map(({ params }) => params.get('restaurantId')))
      .toEqual(['101', '102', '102']);
  });

  it('cancela el detalle anterior al cambiar de sede antes de recibirlo', async () => {
    await open();
    detailResponse = new Subject<HttpResponse<unknown>>();
    button(`Pedido #${orderId}`).click();
    harness.detectChanges();
    expect(text()).toContain('Cargando detalle');
    expect(detailResponse.observed).toBeTrue();
    selectReader();
    await render();
    expect(detailResponse.observed).toBeFalse();
    detailResponse.next(new HttpResponse({ body: current }));
    expect(text()).not.toContain('Detalle del pedido');
    expect(requests.some(({ url }) => url === offersUrl || url === ridersUrl)).toBeFalse();
  });

  it('relee cola, detalle e historial al invalidar y cierra el stream al desmontar', async () => {
    await open();
    await click(`Pedido #${orderId}`);
    await click('Siguiente', pagination('Páginas de riders'));
    chooseRider();
    const requestCount = requests.length;
    current = { ...current, version: 4, dispatchStatus: 'OFFERED' };
    sources[0].invalidate();
    await render();
    expect(requests.slice(requestCount).map(({ url }) => url)).toEqual(jasmine.arrayWithExactContents([
      orders, orderUrl, offersUrl,
    ]));
    expect(text()).toContain('Versión 4');
    expect(harness.routeNativeElement!.querySelector<HTMLSelectElement>('#dispatch-rider')?.value).toBe(riderId);
    expect(commands()).toEqual([]);

    harness.fixture.destroy();
    expect(sources[0].close).toHaveBeenCalledTimes(1);
  });

  it('mantiene el mismo comando tras un 408 y confirma contra el historial', async () => {
    await open();
    await click(`Pedido #${orderId}`);
    expect(text()).toContain('No hay riders elegibles');
    expect(text()).toContain('No hay ofertas');
    await click('Siguiente', pagination('Páginas de riders'));
    chooseRider();
    writeStatus = 408;
    await click('Enviar oferta');
    expect(commands()).toEqual([{
      riderId, expectedVersion: 3, requestId: jasmine.stringMatching(/^[0-9a-f-]{36}$/),
    }]);
    expect(text()).toContain('El servidor no confirmó el resultado');
    expect(text()).not.toContain('Oferta registrada');
    expect(siteSelect().disabled).toBeTrue();
    current = { ...current, version: 4, dispatchStatus: 'ASSIGNED' };
    const requestCount = requests.length;
    sources[0].invalidate();
    await render();
    expect(requests.length).toBe(requestCount);
    await click('Actualizar tablero');
    expect(text()).toContain('Versión 4');
    writeStatus = 200;
    await click('Reenviar la misma oferta');
    expect(commands()[1]).toEqual(commands()[0]);
    expect(text()).toContain('Oferta registrada para el rider');
    expect(text()).toContain('Pendiente');
    expect(text()).toContain('21/01/2030 12:04:00 UTC');
    expect(siteSelect().disabled).toBeFalse();
  });

  it('bloquea un comando nuevo tras 409 hasta que la relectura termine bien', async () => {
    await open();
    await click(`Pedido #${orderId}`);
    await click('Siguiente', pagination('Páginas de riders'));
    chooseRider();
    writeStatus = 409;
    await click('Enviar oferta');
    expect(button('Enviar oferta').disabled).toBeTrue();
    expect(text()).toContain('Actualiza el tablero antes de decidir otra oferta');
    expect(text()).not.toContain('Reenviar la misma oferta');
    let requestCount = requests.length;
    sources[0].invalidate();
    await render();
    expect(requests.length).toBe(requestCount);
    detailStatus = 500;
    await click('Actualizar tablero');
    expect(text()).not.toContain('Enviar oferta');
    expect(commands().length).toBe(1);
    detailStatus = 200;
    writeStatus = 201;
    current = { ...current, version: 4 };
    requestCount = requests.length;
    sources[0].invalidate();
    await render();
    expect(requests.length).toBe(requestCount);
    await click('Actualizar tablero');
    chooseRider();
    await click('Enviar oferta');
    expect(commands()[1]?.expectedVersion).toBe(4);
    expect(commands()[1]?.requestId).not.toBe(commands()[0].requestId);
  });

  it('distingue el fallo de cola o riders de una lista vacía y permite recuperar la lectura', async () => {
    queueStatus = 500;
    ridersStatus = 500;
    await open();
    expect(text()).toContain('No se pudo cargar la cola de despacho');
    expect(text()).not.toContain('No hay pedidos');
    queueStatus = 200;
    await click('Actualizar tablero');
    await click('Siguiente', pagination('Páginas de pedidos'));
    expect(text()).toContain('No hay pedidos de despacho');
    await click('Anterior', pagination('Páginas de pedidos'));
    await click(`Pedido #${orderId}`);
    expect(text()).toContain('No se pudieron consultar los riders elegibles');
    expect(text()).not.toContain('No hay riders elegibles');
    ridersStatus = 200;
    await click('Actualizar tablero');
    expect(text()).toContain('No hay riders elegibles');
  });
});
