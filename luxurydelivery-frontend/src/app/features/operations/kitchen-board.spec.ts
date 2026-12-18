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
import { KitchenCommand, KitchenOrder } from './services/kitchen-api';
import { EventSourceDouble } from './testing/event-source-double.spec';

const kitchenUrl = '/operations/kitchen';
const ordersUrl = '/api/v1/orders';
const orderId = '9007199254740993';
const detailUrl = `${ordersUrl}/${orderId}`;
const directApi = 'http://127.0.0.1:49191';
const pending: KitchenOrder = {
  view: 'KITCHEN', restaurantId: '101', orderId, version: 3, state: 'PENDING',
  availableActions: ['ACCEPT', 'REJECT'], createdAt: '2030-01-21T11:50:00Z', acceptBy: '2030-01-21T12:00:00Z',
  lines: [{ productId: '401', name: 'Sopa de temporada', quantity: 2 }],
};

describe('Cocina conectada a v1', () => {
  let harness: RouterTestingHarness;
  let sources: EventSourceDouble[];
  let requests: HttpRequest<unknown>[];
  let memberships: { restaurantId: string; roles: string[]; permissions: string[] }[];
  let current: KitchenOrder;
  let queueStatus: number;
  let writeStatus: number;
  let writeResponse: Subject<HttpResponse<unknown>> | undefined;

  beforeEach(() => {
    sources = EventSourceDouble.install();
    requests = [];
    memberships = [
      { restaurantId: '101', roles: ['KITCHEN'], permissions: ['orders:read', 'orders:kitchen'] },
      { restaurantId: '102', roles: ['RESTAURANT_ADMIN'], permissions: ['orders:read', 'catalog:admin'] },
      { restaurantId: '103', roles: ['SUPPORT'], permissions: ['orders:read'] },
    ];
    current = { ...pending };
    queueStatus = 200;
    writeStatus = 200;
    writeResponse = undefined;
  });

  function handle(request: HttpRequest<unknown>) {
    requests.push(request);
    const respond = (body: unknown) => of(new HttpResponse({ body }));
    const fail = (status: number) => throwError(() => new HttpErrorResponse({ status }));
    const url = request.url.replace(directApi, '').replace(/^\/(auth|restaurant)\//, '/api/$1/');
    switch (url) {
      case '/api/auth/session/refresh':
        return fail(401);
      case '/api/auth/session/logout':
        return respond(null);
      case '/api/auth/session/login':
        return respond({
          accessToken: 'kitchen-fixture', expiresAt: '2099-01-01T00:00:00Z',
          profile: { username: 'fixture', roles: ['EMPLOYEE'] },
        });
      case '/api/v1/me':
        return respond({ userId: '108', permissions: ['platform:admin'], memberships });
      case '/api/restaurant/101':
      case '/api/restaurant/102':
        return respond({ name: `Sede ${request.url.slice(-3)}`, active: true, categoryDTOList: [] });
      case ordersUrl: {
        expect(request.params.get('view')).toBe('KITCHEN');
        expect(request.headers.get('Authorization')).toBe('Bearer kitchen-fixture');
        if (queueStatus !== 200) return fail(queueStatus);
        const page = Number(request.params.get('page'));
        const site = request.params.get('restaurantId');
        return respond({
          items: page === 0 && current.state !== 'CANCELLED' ? [{ ...current, restaurantId: site }] : [],
          page, size: 20, hasNext: page === 0,
        });
      }
      case detailUrl:
        expect(request.params.get('view')).toBe('KITCHEN');
        return respond({ ...current, address: 'Dirección privada', totals: { internal: 'Importe privado' } });
      case `${detailUrl}/actions`: {
        if (writeResponse) return writeResponse;
        if (writeStatus !== 200) return fail(writeStatus);
        const command = request.body as KitchenCommand;
        const state = command.action === 'ACCEPT' ? 'IN_KITCHEN' : command.action === 'REJECT' ? 'CANCELLED' : 'READY';
        current = {
          ...current, state, version: current.version + 1,
          availableActions: state === 'IN_KITCHEN' ? ['MARK_READY'] : [],
        };
        return respond(current);
      }
      default:
        throw new Error(`Petición inesperada: ${request.method} ${request.url}`);
    }
  }

  async function open(authenticated = true, enabled = true, baseUrl = '/api'): Promise<void> {
    TestBed.configureTestingModule({
      providers: [
        provideRouter(enabled ? [...operationsKitchenRoutes, ...routes] : routes),
        provideHttpClient(withInterceptors([errorInterceptor, authInterceptor])),
        { provide: API_BASE_URL, useValue: baseUrl },
        { provide: HttpBackend, useValue: { handle } },
      ],
    });
    if (authenticated) await firstValueFrom(TestBed.inject(Auth).login('fixture', 'fixture'));
    harness = await RouterTestingHarness.create(kitchenUrl);
    harness.fixture.autoDetectChanges();
    await harness.fixture.whenStable();
  }

  function button(label: string): HTMLButtonElement | undefined {
    return Array.from(harness.routeNativeElement!.querySelectorAll('button'))
      .find((element) => element.textContent?.trim().startsWith(label));
  }

  function click(label: string): void {
    expect(button(label)).withContext(label).toBeDefined();
    button(label)!.click();
    harness.detectChanges();
  }

  function text(): string {
    return harness.routeNativeElement!.textContent ?? '';
  }

  function commands(): KitchenCommand[] {
    return requests.filter(({ method, url }) => method === 'POST' && url.endsWith('/actions'))
      .map(({ body }) => body as KitchenCommand);
  }

  it('mantiene la ruta ausente sin opt-in', async () => {
    await open(false, false);
    expect(TestBed.inject(Router).url).toBe('/login?returnUrl=%2Fdashboard');
    expect(sources).toEqual([]);
  });

  it('exige la sesión real antes de leer ámbitos', async () => {
    await open(false);
    expect(TestBed.inject(Router).url).toBe('/login?returnUrl=%2Foperations%2Fkitchen');
    expect(requests.map(({ url }) => url)).toEqual(['/api/auth/session/refresh']);
    expect(sources).toEqual([]);
  });

  it('filtra sedes por permiso efectivo y deja al admin local en solo lectura', async () => {
    await open();
    expect(sources.map(({ url }) => url)).toEqual([`${location.origin}/api/auth/session/order-updates/101`]);
    const select = harness.routeNativeElement!.querySelector<HTMLSelectElement>('#kitchen-site')!;
    expect(Array.from(select.options, ({ value }) => value)).toEqual(['101', '102']);
    click(`Pedido #${orderId}`);
    expect(text()).toContain('2 × Sopa de temporada');
    expect(text()).not.toContain('Dirección privada');
    expect(text()).not.toContain('Importe privado');
    expect(button('Aceptar pedido')).toBeDefined();

    select.value = '102';
    select.dispatchEvent(new Event('change'));
    harness.detectChanges();
    expect(sources[0].close).toHaveBeenCalledTimes(1);
    expect(sources[1].url).toBe(`${location.origin}/api/auth/session/order-updates/102`);
    sources[0].invalidate();
    harness.detectChanges();
    click(`Pedido #${orderId}`);
    expect(text()).toContain('El pedido no está disponible en esta sede.');
    expect(text()).not.toContain('Sopa de temporada');
    current = { ...current, restaurantId: '102' };
    click(`Pedido #${orderId}`);
    expect(text()).toContain('Solo lectura');
    expect(text()).toContain('Sopa de temporada');
    expect(button('Aceptar pedido')).toBeUndefined();
    expect(button('Rechazar pedido')).toBeUndefined();
    expect(commands()).toEqual([]);
    expect(requests.filter(({ url }) => url === ordersUrl).map(({ params }) => params.get('restaurantId')))
      .toEqual(['101', '102']);
  });

  it('no consulta pedidos para una cuenta con lectura genérica sin ámbito de cocina', async () => {
    memberships = [{ restaurantId: '103', roles: ['SUPPORT'], permissions: ['orders:read'] }];
    await open();
    expect(text()).toContain('Tu cuenta no tiene sedes con acceso a cocina.');
    expect(requests.some(({ url }) => url.startsWith(ordersUrl))).toBeFalse();
    expect(sources).toEqual([]);
  });

  it('mantiene REST sin abrir SSE cuando la API no usa el proxy', async () => {
    await open(true, true, directApi);
    expect(text()).toContain(`Pedido #${orderId}`);
    expect(sources).toEqual([]);
  });

  it('reconsulta por una señal o a los 30 s sin perder el borrador ni el foco', async () => {
    const timer = spyOn(window, 'setInterval').and.returnValue(91);
    const clearTimer = spyOn(window, 'clearInterval');
    await open();
    click(`Pedido #${orderId}`);
    click('Rechazar pedido');
    const reason = harness.routeNativeElement!.querySelector<HTMLTextAreaElement>('#kitchen-reason')!;
    reason.value = 'No quedan raciones';
    reason.focus();

    sources[0].dispatchEvent(new Event('open'));
    current = { ...current, version: 4 };
    sources[0].invalidate();
    harness.detectChanges();
    expect(text()).toContain('Versión 4');
    expect(reason.value).toBe('No quedan raciones');
    expect(document.activeElement).toBe(reason);
    expect(commands()).toEqual([]);

    expect(timer).toHaveBeenCalledOnceWith(jasmine.any(Function), 30_000);
    const poll = timer.calls.mostRecent().args[0] as () => void;
    current = { ...current, version: 5 };
    poll();
    harness.detectChanges();
    expect(text()).toContain('Versión 5');

    await firstValueFrom(TestBed.inject(Auth).logout());
    harness.detectChanges();
    expect(sources[0].close).toHaveBeenCalledTimes(1);
    expect(clearTimer).toHaveBeenCalledWith(91);
    const requestCount = requests.length;
    poll();
    sources[0].invalidate();
    harness.detectChanges();
    expect(requests.length).toBe(requestCount);
  });

  it('agrupa señales durante un comando y relee una vez tras la respuesta confirmada', async () => {
    await open();
    click(`Pedido #${orderId}`);
    writeResponse = new Subject();
    click('Aceptar pedido');
    const requestCount = requests.length;
    sources[0].invalidate();
    harness.detectChanges();
    sources[0].invalidate();
    harness.detectChanges();
    expect(requests.length).toBe(requestCount);
    expect(text()).toContain('Versión 3');

    current = { ...current, state: 'IN_KITCHEN', version: 5, availableActions: ['MARK_READY'] };
    writeResponse.next(new HttpResponse({ body: { ...current, version: 4 } }));
    writeResponse.complete();
    harness.detectChanges();
    expect(requests.slice(requestCount).map(({ url }) => url)).toEqual([ordersUrl, detailUrl]);
    expect(text()).toContain('Versión 5');
    expect(commands().length).toBe(1);
  });

  it('hace reintento idéntico tras perder la respuesta y usa la versión nueva para marcar listo', async () => {
    await open();
    click(`Pedido #${orderId}`);
    writeStatus = 503;
    click('Aceptar pedido');
    const requestCount = requests.length;
    sources[0].invalidate();
    harness.detectChanges();
    expect(requests.length).toBe(requestCount);
    expect(text()).toContain('El servidor no confirmó el resultado');
    expect(button('Aceptar pedido')?.disabled).toBeTrue();
    expect(commands()[0]).toEqual({
      action: 'ACCEPT', expectedVersion: 3, requestId: jasmine.stringMatching(/^[0-9a-f-]{36}$/),
    });
    writeStatus = 200;
    click('Reintentar la misma acción');
    expect(commands()[1]).toEqual(commands()[0]);
    expect(text()).toContain('Versión 4');
    click('Marcar como listo');
    expect(commands()[2]).toEqual({
      action: 'MARK_READY', expectedVersion: 4, requestId: jasmine.any(String),
    });
    expect(commands()[2].requestId).not.toBe(commands()[0].requestId);
    expect(text()).toContain('Listo para recoger');
  });

  it('exige releer tras 409 y solo envía un nuevo rechazo al confirmarlo con la versión leída', async () => {
    await open();
    click(`Pedido #${orderId}`);
    writeStatus = 409;
    click('Aceptar pedido');
    expect(button('Aceptar pedido')?.disabled).toBeTrue();
    expect(button('Reintentar la misma acción')).toBeUndefined();
    expect(text()).toContain('Recarga el detalle');
    expect(commands().length).toBe(1);

    current = { ...current, version: 4 };
    const requestCount = requests.length;
    sources[0].invalidate();
    harness.detectChanges();
    expect(requests.length).toBe(requestCount);
    expect(button('Aceptar pedido')?.disabled).toBeTrue();
    writeStatus = 200;
    click('Recargar cola y detalle');
    expect(text()).toContain('Versión 4');
    click('Rechazar pedido');
    const reason = harness.routeNativeElement!.querySelector<HTMLTextAreaElement>('#kitchen-reason')!;
    reason.value = '   ';
    click('Confirmar rechazo');
    expect(commands().length).toBe(1);
    expect(text()).toContain('Indica un motivo de rechazo');
    reason.value = '  No quedan raciones  ';
    click('Confirmar rechazo');
    expect(commands()[1]).toEqual({
      action: 'REJECT', expectedVersion: 4, reason: 'No quedan raciones', requestId: jasmine.any(String),
    });
    expect(commands()[1].requestId).not.toBe(commands()[0].requestId);
    expect(text()).toContain('Cancelado');
  });

  it('distingue error de cola y página vacía, recuperándose con una recarga', async () => {
    queueStatus = 500;
    await open();
    expect(text()).toContain('No se pudo cargar la cola de cocina.');
    expect(text()).not.toContain('No hay pedidos');
    queueStatus = 200;
    click('Recargar cola y detalle');
    click('Siguiente');
    expect(text()).toContain('No hay pedidos de cocina en esta página.');
    expect(requests.at(-1)?.params.get('page')).toBe('1');
    click('Anterior');
    expect(text()).toContain(`Pedido #${orderId}`);
  });
});
