import {
  HttpTestingController,
  provideHttpClientTesting,
  TestRequest,
} from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter, Router } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import type { components } from '../../../../../contracts/generated/api-v1';
import { routes } from '../../app.routes.dispatch';
import { DemoRiderSession } from '../../core/auth/demo-rider-session';

type Assignment = components['schemas']['Assignment'];
type Message = components['schemas']['AssignmentMessage'];
type Offer = components['schemas']['Offer'];
type Me = components['schemas']['Me'];

const RIDER = '9007199254740993';
const SECOND_RIDER = '106';
const TOKEN = 'e30.eyJzdWIiOiIxMDUifQ.signature';
const OTHER_TOKEN = 'e30.eyJzdWIiOiIxMDYifQ.signature';
const OFFERS = '/api/v1/rider/offers';
const AVAILABILITY = '/api/v1/rider/availability';
const ACTIVE_ASSIGNMENT = '/api/v1/rider/assignment';
const OWN_ID = '00000000-0000-4000-8000-000000000007';
const ASSIGNMENT_ID = '00000000-0000-4000-8000-000000000009';
const DETAIL = `/api/v1/assignments/${ASSIGNMENT_ID}`;
const ASSIGNMENT_ACTIONS = `${DETAIL}/actions`;
const MESSAGES = `${DETAIL}/messages`;
const TEST_PIN = '048173';

describe('Ofertas de despacho local', () => {
  let harness: RouterTestingHarness;
  let http: HttpTestingController;

  beforeEach(async () => {
    const [root] = routes;
    TestBed.configureTestingModule({
      providers: [
        provideRouter([
          { ...root, providers: [...root.providers!, ...provideHttpClientTesting()] },
        ]),
      ],
    });
    harness = await RouterTestingHarness.create('/turno');
    http = harness.routeDebugElement!.injector.get(HttpTestingController);
  });

  afterEach(() => {
    http.verify();
    vi.useRealTimers();
  });

  function offer(overrides: Partial<Offer> = {}): Offer {
    return {
      offerId: OWN_ID,
      orderId: '201',
      restaurantId: '101',
      riderId: RIDER,
      expiresAt: new Date(Date.now() + 60_000).toISOString(),
      status: 'PENDING',
      version: 3,
      ...overrides,
    };
  }

  function page(request: TestRequest, items: Offer[] = [], hasNext = false): void {
    request.flush({ items, page: Number(request.request.params.get('page')), size: 20, hasNext });
  }

  function assignment(overrides: Partial<Assignment> = {}): Assignment {
    return {
      assignmentId: ASSIGNMENT_ID,
      orderId: '201',
      restaurantId: '101',
      riderId: RIDER,
      version: 0,
      status: 'ACTIVE',
      orderState: 'IN_KITCHEN',
      availableActions: [],
      ...overrides,
    };
  }

  function onDelivery(availableActions: Assignment['availableActions'] = ['DELIVER']): Assignment {
    return assignment({
      version: 1,
      orderState: 'ON_DELIVERY',
      availableActions,
      deliveryAddress: {
        line: 'Destino sintético',
        postalCode: '41001',
        locality: 'Ciudad de prueba',
      },
    });
  }

  function completed(): Assignment {
    return assignment({ version: 2, orderState: 'DELIVERED', status: 'COMPLETED' });
  }

  function message(sequence: number, overrides: Partial<Message> = {}): Message {
    return {
      messageId: crypto.randomUUID(),
      clientMessageId: crypto.randomUUID(),
      sequence,
      sender: 'CLIENT',
      text: 'Mensaje de prueba',
      createdAt: '2026-12-18T10:30:00Z',
      ...overrides,
    };
  }

  function messagePage(request: TestRequest, items: Message[] = [], hasNext = false): void {
    request.flush({ items, nextAfter: items.at(-1)?.sequence ?? 0, hasNext });
  }

  function me(overrides: Partial<Me> = {}): Me {
    return {
      userId: RIDER,
      globalRoles: ['RIDER'],
      permissions: ['rider:operate'],
      memberships: [],
      ...overrides,
    };
  }

  function submit(value: string, selector = 'form input'): void {
    const input = harness.routeNativeElement!.querySelector<HTMLInputElement | HTMLTextAreaElement>(
      selector,
    )!;
    input.value = value;
    input.dispatchEvent(new Event('input'));
    input.form!.requestSubmit();
  }

  async function getRequest(
    path: string,
    method: 'GET' | 'PUT' | 'POST' = 'GET',
  ): Promise<TestRequest> {
    return vi.waitFor(() =>
      http.expectOne((request) => request.url === path && request.method === method),
    );
  }

  function text(): string {
    return harness.routeNativeElement!.textContent!;
  }

  function click(label: string): void {
    const button = [...harness.routeNativeElement!.querySelectorAll('button')].find(
      (button) => button.textContent?.trim().replace(/\s+/g, ' ') === label,
    );
    expect(button).toBeDefined();
    button!.click();
  }

  async function connect(
    token = TOKEN,
    current = me(),
    active: Assignment | null = null,
  ): Promise<TestRequest> {
    submit(token);
    const request = await getRequest('/api/v1/me');
    expect(request.request.headers.get('Authorization')).toBe(`Bearer ${token}`);
    request.flush(current);
    const lookup = await getRequest(ACTIVE_ASSIGNMENT);
    expect(lookup.request.headers.get('Authorization')).toBe(`Bearer ${token}`);
    lookup.flush(active);
    return getRequest(OFFERS);
  }

  it('protege la navegación y rechaza códigos mock y permisos solo locales', async () => {
    expect(TestBed.inject(Router).url).toBe('/invitacion');
    submit('DEMO-ALBA');
    await harness.fixture.whenStable();
    expect(text()).toContain('token de acceso válido');
    http.expectNone(() => true);

    submit(TOKEN);
    (await getRequest('/api/v1/me')).flush(
      me({
        permissions: ['orders:read'],
        memberships: [
          { restaurantId: '101', roles: ['DISPATCHER'], permissions: ['dispatch:write'] },
        ],
      }),
    );
    await harness.fixture.whenStable();
    expect(text()).toContain('no tiene permiso de reparto');
    expect(TestBed.inject(DemoRiderSession).dispatch()).toBeNull();
    http.expectNone(OFFERS);
  });

  it('carga solo ofertas propias vigentes, mantiene los IDs como texto y puede paginar', async () => {
    const request = await connect();
    expect(request.request.headers.get('Authorization')).toBe(`Bearer ${TOKEN}`);
    expect(request.request.params.keys()).toEqual(['page']);
    page(
      request,
      [
        offer(),
        offer({
          offerId: 'expired',
          orderId: '202',
          expiresAt: new Date(Date.now() - 1).toISOString(),
        }),
        offer({ offerId: 'other-rider', orderId: '203', riderId: SECOND_RIDER }),
        offer({ offerId: 'closed', orderId: '204', status: 'DECLINED' }),
      ],
      true,
    );
    await harness.fixture.whenStable();
    expect(text()).toContain(`Rider ${RIDER}`);
    expect(text()).not.toContain('Abrir chat');
    expect(text()).toContain('Pedido 201');
    expect(text()).not.toMatch(/Pedido 20[234]|PIN|Recoger/);
    expect(text()).toContain('Aceptar pedido 201');
    const date = harness.routeNativeElement!.querySelector('time');
    expect(date?.dateTime).toMatch(/Z$/);

    click('Siguiente');
    const next = await getRequest(OFFERS);
    expect(next.request.params.get('page')).toBe('1');
    page(next, [offer({ orderId: '205' })]);
    await harness.fixture.whenStable();
    expect(text()).toContain('Pedido 205');
    expect(text()).not.toContain('Pedido 201');
  });

  it('retira una oferta que vence mientras la pantalla está abierta', async () => {
    vi.useFakeTimers({ toFake: ['Date', 'setInterval', 'clearInterval'] });
    const request = await connect();
    page(request, [offer({ expiresAt: new Date(Date.now() + 1_000).toISOString() })]);
    await harness.fixture.whenStable();
    expect(text()).toContain('Pedido 201');

    vi.advanceTimersByTime(2_000);
    await harness.fixture.whenStable();
    expect(text()).not.toContain('Pedido 201');
    http.expectNone((request) => request.method !== 'GET');
  });

  it('envía disponibilidad con sede explícita y al reentrar recupera ofertas sin reescribir el turno', async () => {
    page(await connect());
    await harness.fixture.whenStable();
    expect(text()).toContain('Disponibilidad sin confirmar');
    submit('9007199254740995');
    const write = await getRequest(AVAILABILITY, 'PUT');
    expect(write.request.headers.get('Authorization')).toBe(`Bearer ${TOKEN}`);
    expect(write.request.params.get('restaurantId')).toBe('9007199254740995');
    expect(write.request.body).toEqual({ available: true });
    write.flush({ available: true });
    page(await getRequest(OFFERS), [offer()]);
    await harness.fixture.whenStable();
    expect(text()).toContain('Disponible en la sede 9007199254740995.');

    click('Cerrar sesión de prueba');
    await harness.fixture.whenStable();
    await harness.navigateByUrl('/turno');
    expect(TestBed.inject(Router).url).toBe('/invitacion');
    http.expectNone((request) => request.method !== 'GET');
    const reopened = await connect(OTHER_TOKEN, me({ userId: SECOND_RIDER }));
    expect(reopened.request.headers.get('Authorization')).toBe(`Bearer ${OTHER_TOKEN}`);
    page(reopened, [offer({ riderId: SECOND_RIDER, orderId: '207' })]);
    await harness.fixture.whenStable();
    expect(text()).toContain('Pedido 207');
    expect(text()).not.toContain('Pedido 201');
    expect(text()).toContain('Disponibilidad sin confirmar');

    click('Marcar no disponible');
    const stop = await getRequest(AVAILABILITY, 'PUT');
    expect(stop.request.params.keys()).toEqual([]);
    expect(stop.request.body).toEqual({ available: false });
    stop.flush({ available: false });
    page(await getRequest(OFFERS));
    await harness.fixture.whenStable();
    expect(text()).toContain('Sin disponibilidad.');
  });

  it('rechaza con requestId y versión; una oferta cerrada se vuelve a consultar', async () => {
    page(await connect(), [offer()]);
    await harness.fixture.whenStable();
    click('Rechazar pedido 201');
    const response = await getRequest(`${OFFERS}/${OWN_ID}/actions`, 'POST');
    expect(response.request.body).toEqual({
      action: 'DECLINE',
      expectedVersion: 3,
      requestId: expect.any(String),
    });
    expect(response.request.headers.get('Authorization')).toBe(`Bearer ${TOKEN}`);
    response.flush({ code: 'dispatch.offer-closed' }, { status: 409, statusText: 'Conflict' });
    page(await getRequest(OFFERS));
    await harness.fixture.whenStable();
    expect(text()).toContain('La oferta ya no está disponible');
    expect(text()).not.toContain('Pedido 201');
  });

  it('reconsulta si se pierde la respuesta y reintenta un rechazo vigente con la misma clave', async () => {
    page(await connect(), [offer()]);
    await harness.fixture.whenStable();
    click('Rechazar pedido 201');
    const response = await getRequest(`${OFFERS}/${OWN_ID}/actions`, 'POST');
    const firstCommand = response.request.body;
    response.error(new ProgressEvent('error'));
    page(await getRequest(OFFERS), [offer()]);
    await harness.fixture.whenStable();
    expect(text()).toContain('No se confirmó el rechazo');
    http.expectNone((request) => request.method === 'POST');

    click('Reintentar rechazo del pedido 201');
    const retry = await getRequest(`${OFFERS}/${OWN_ID}/actions`, 'POST');
    expect(retry.request.body).toEqual(firstCommand);
    retry.flush(offer({ status: 'DECLINED', version: 4 }));
    page(await getRequest(OFFERS));
    await harness.fixture.whenStable();
    expect(text()).toContain('Rechazo confirmado');
  });

  it('sólo confirma la aceptación con el recibo y assignmentId del servidor', async () => {
    page(await connect(), [offer()]);
    await harness.fixture.whenStable();
    click('Aceptar pedido 201');
    const response = await getRequest(`${OFFERS}/${OWN_ID}/actions`, 'POST');
    expect(response.request.body).toEqual({
      action: 'ACCEPT',
      expectedVersion: 3,
      requestId: expect.any(String),
    });
    expect(response.request.headers.get('Authorization')).toBe(`Bearer ${TOKEN}`);
    expect(text()).not.toContain('Aceptación confirmada');
    response.flush(offer({ status: 'ACCEPTED', version: 4, assignmentId: ASSIGNMENT_ID }));
    (await getRequest(DETAIL)).flush(assignment());
    page(await getRequest(OFFERS));
    await harness.fixture.whenStable();

    expect(text()).toContain('Aceptación confirmada para el pedido 201');
    expect(text()).toContain(ASSIGNMENT_ID);
    expect(text()).not.toMatch(/Aceptar pedido 201|PIN|Recoger/);
  });

  it('recupera un ACCEPT perdido con el mismo cuerpo aunque la oferta ya no esté pendiente', async () => {
    page(await connect(), [offer()]);
    await harness.fixture.whenStable();
    click('Aceptar pedido 201');
    const response = await getRequest(`${OFFERS}/${OWN_ID}/actions`, 'POST');
    const firstCommand = response.request.serializeBody();
    response.error(new ProgressEvent('error'));
    page(await getRequest(OFFERS));
    await harness.fixture.whenStable();
    expect(text()).toContain('No se confirmó la aceptación');
    expect(text()).not.toContain(ASSIGNMENT_ID);
    http.expectNone((request) => request.method === 'POST');

    click('Actualizar ofertas');
    page(await getRequest(OFFERS));
    await harness.fixture.whenStable();
    expect(text()).not.toContain('Aceptar pedido 201');
    click('Reintentar aceptación del pedido 201');
    const retry = await getRequest(`${OFFERS}/${OWN_ID}/actions`, 'POST');
    expect(retry.request.serializeBody()).toEqual(firstCommand);
    retry.flush(offer({ status: 'ACCEPTED', version: 4, assignmentId: ASSIGNMENT_ID }));
    (await getRequest(DETAIL)).flush(assignment());
    page(await getRequest(OFFERS));
    await harness.fixture.whenStable();

    expect(text()).toContain('Aceptación confirmada para el pedido 201');
    expect(text()).toContain(ASSIGNMENT_ID);
    expect(text()).not.toContain('Reintentar aceptación');
  });

  it('explica el 409 de aceptación sin inventar una asignación ni dejar un reintento', async () => {
    page(await connect(), [offer()]);
    await harness.fixture.whenStable();
    click('Aceptar pedido 201');
    (await getRequest(`${OFFERS}/${OWN_ID}/actions`, 'POST')).flush(
      { code: 'dispatch.offer-closed' },
      { status: 409, statusText: 'Conflict' },
    );
    page(await getRequest(OFFERS));
    await harness.fixture.whenStable();
    expect(text()).toContain('Puede haber caducado o haberse asignado a otro rider.');
    expect(text()).not.toMatch(
      /Identificador de asignación|Reintentar aceptación|Aceptar pedido 201/,
    );
  });

  it('conserva la oferta si el servidor indica que la asignación no está disponible', async () => {
    page(await connect(), [offer()]);
    await harness.fixture.whenStable();
    click('Aceptar pedido 201');
    (await getRequest(`${OFFERS}/${OWN_ID}/actions`, 'POST')).flush(
      { code: 'dispatch.assignment-unavailable' },
      { status: 503, statusText: 'Service Unavailable' },
    );
    page(await getRequest(OFFERS), [offer()]);
    await harness.fixture.whenStable();
    expect(text()).toContain('La asignación aún no está disponible');
    expect(text()).toContain('Aceptar pedido 201');
    expect(text()).not.toContain('Identificador de asignación');
  });

  it('permite recuperar la aceptación si se recibe un resultado sin assignmentId', async () => {
    page(await connect(), [offer()]);
    await harness.fixture.whenStable();
    click('Aceptar pedido 201');
    (await getRequest(`${OFFERS}/${OWN_ID}/actions`, 'POST')).flush(
      offer({ status: 'ACCEPTED', version: 4 }),
    );
    page(await getRequest(OFFERS));
    await harness.fixture.whenStable();
    expect(text()).toContain('Reintentar aceptación');
    expect(text()).not.toContain('Aceptación confirmada');
  });

  it('restaura el encargo propio y muestra sólo las acciones y direcciones de su fase', async () => {
    page(
      await connect(
        TOKEN,
        me(),
        assignment({
          pickupAddress: {
            line: 'Recogida sintética',
            postalCode: '41001',
            locality: 'Ciudad de prueba',
          },
          deliveryAddress: onDelivery().deliveryAddress,
        }),
      ),
    );
    await harness.fixture.whenStable();
    expect(text()).toContain('En preparación');
    expect(text()).toContain('Recogida sintética');
    expect(text()).not.toMatch(/Confirmar recogida|Destino sintético|PIN del cliente/);

    click('Actualizar encargo');
    (await getRequest(DETAIL)).flush(
      assignment({ orderState: 'READY', availableActions: ['PICK_UP'] }),
    );
    await harness.fixture.whenStable();
    click('Confirmar recogida');
    const pickup = await getRequest(ASSIGNMENT_ACTIONS, 'POST');
    expect(pickup.request.body).toEqual({
      action: 'PICK_UP',
      expectedVersion: 0,
      requestId: expect.any(String),
    });
    pickup.flush(onDelivery());
    await harness.fixture.whenStable();
    expect(text()).toContain('Destino sintético');
    expect(text()).toContain('Confirmar entrega');
    expect(text()).not.toMatch(/Recogida sintética|Confirmar recogida/);

    submit('123x', '#dispatch-pin');
    await harness.fixture.whenStable();
    expect(text()).toContain('Introduce exactamente seis cifras');
    http.expectNone(ASSIGNMENT_ACTIONS);
  });

  it('reenvía la entrega idéntica cuando se pierde la respuesta y limpia el PIN del campo', async () => {
    page(await connect(TOKEN, me(), onDelivery()));
    await harness.fixture.whenStable();
    submit(TEST_PIN, '#dispatch-pin');
    const delivery = await getRequest(ASSIGNMENT_ACTIONS, 'POST');
    const sent = delivery.request.serializeBody();
    expect(delivery.request.body).toEqual({
      action: 'DELIVER',
      pin: TEST_PIN,
      expectedVersion: 1,
      requestId: expect.any(String),
    });
    expect(delivery.request.params.keys()).toEqual([]);
    delivery.error(new ProgressEvent('error'));
    await harness.fixture.whenStable();
    expect(text()).toContain('No llegó la confirmación');
    expect(harness.routeNativeElement!.querySelector('#dispatch-pin')).toBeNull();
    expect(localStorage.length + sessionStorage.length).toBe(0);

    click('Actualizar ofertas');
    page(await getRequest(OFFERS), [offer({ orderId: '202' })]);
    await harness.fixture.whenStable();
    click('Aceptar pedido 202');
    http.expectNone(`${OFFERS}/${OWN_ID}/actions`);

    click('Actualizar encargo');
    (await getRequest(DETAIL)).flush(onDelivery([]));
    await harness.fixture.whenStable();
    expect(text()).not.toContain('Entrega confirmada');
    click('Reintentar acción del encargo');
    const retry = await getRequest(ASSIGNMENT_ACTIONS, 'POST');
    expect(retry.request.serializeBody()).toEqual(sent);
    retry.flush(completed());
    await harness.fixture.whenStable();
    expect(text()).toContain('Entrega confirmada');
    expect(text()).not.toMatch(/Destino sintético|PIN del cliente|Reintentar acción/);
  });

  it('recupera por ID una entrega completada aunque el encargo ya no esté activo', async () => {
    page(await connect(TOKEN, me(), onDelivery()));
    await harness.fixture.whenStable();
    submit(TEST_PIN, '#dispatch-pin');
    (await getRequest(ASSIGNMENT_ACTIONS, 'POST')).flush(null, {
      status: 504,
      statusText: 'Timeout',
    });
    await harness.fixture.whenStable();
    click('Actualizar encargo');
    (await getRequest(DETAIL)).flush(completed());
    await harness.fixture.whenStable();
    expect(text()).toContain('Entrega confirmada');
    expect(text()).not.toMatch(/Destino sintético|Reintentar acción/);
    http.expectNone(ACTIVE_ASSIGNMENT);
    http.expectNone(ASSIGNMENT_ACTIONS);
  });

  it('trata el rechazo de PIN como definitivo y permite un intento nuevo si el servidor lo admite', async () => {
    page(await connect(TOKEN, me(), onDelivery()));
    await harness.fixture.whenStable();
    submit(TEST_PIN, '#dispatch-pin');
    const delivery = await getRequest(ASSIGNMENT_ACTIONS, 'POST');
    delivery.flush({ code: 'delivery.pin-invalid' }, { status: 422, statusText: 'Invalid' });
    (await getRequest(DETAIL)).flush(onDelivery());
    await harness.fixture.whenStable();
    expect(text()).toContain('El PIN no coincide');
    expect(text()).not.toContain('Reintentar acción');
    expect(
      harness.routeNativeElement!.querySelector<HTMLInputElement>('#dispatch-pin')?.value,
    ).toBe('');

    submit(TEST_PIN, '#dispatch-pin');
    const next = await getRequest(ASSIGNMENT_ACTIONS, 'POST');
    expect(next.request.body.requestId).not.toBe(delivery.request.body.requestId);
    next.flush(
      { code: 'delivery.pin-attempts-exhausted' },
      { status: 429, statusText: 'Exhausted' },
    );
    (await getRequest(DETAIL)).flush(onDelivery([]));
    await harness.fixture.whenStable();
    expect(text()).toContain('Se agotaron los intentos');
    expect(text()).not.toMatch(/PIN del cliente|Reintentar acción/);
  });

  it('retira los datos privados si revocan el encargo y conserva la consulta de ofertas', async () => {
    page(await connect(TOKEN, me(), onDelivery()), [offer()]);
    await harness.fixture.whenStable();
    click('Actualizar encargo');
    (await getRequest(DETAIL)).flush(null, { status: 404, statusText: 'Not Found' });
    await harness.fixture.whenStable();
    expect(text()).toContain('Este encargo ya no está disponible');
    expect(text()).toContain('Aceptar pedido 201');
    expect(text()).not.toMatch(/Destino sintético|PIN del cliente/);
  });

  it('pagina en orden y confirma un reenvío exacto sin duplicarlo ni saltarse mensajes', async () => {
    page(await connect(TOKEN, me(), assignment()));
    await harness.fixture.whenStable();
    http.expectNone((request) => request.url === MESSAGES);

    click('Abrir chat');
    const html = '<strong>Texto literal</strong>';
    const initial = await getRequest(MESSAGES);
    expect(initial.request.headers.get('Authorization')).toBe(`Bearer ${TOKEN}`);
    expect(initial.request.params.get('after')).toBe('0');
    expect(initial.request.cache).toBe('no-store');
    messagePage(initial, [message(1, { text: html })], true);
    await harness.fixture.whenStable();
    expect(text()).toContain(html);
    expect(harness.routeNativeElement!.querySelector('.message-text strong')).toBeNull();

    submit('   ', '#dispatch-message');
    await harness.fixture.whenStable();
    expect(text()).toContain('Escribe un mensaje.');
    http.expectNone((request) => request.method === 'POST');

    const body = '  Mensaje exacto\ncon emoji 🚲  ';
    submit(body, '#dispatch-message');
    const first = await getRequest(MESSAGES, 'POST');
    const original = first.request.serializeBody();
    expect(first.request.body).toEqual({ text: body, clientMessageId: expect.any(String) });
    expect(first.request.headers.get('Authorization')).toBe(`Bearer ${TOKEN}`);
    expect(first.request.params.keys()).toEqual([]);
    first.error(new ProgressEvent('error'));
    await harness.fixture.whenStable();
    expect(text()).toContain('No se pudo confirmar el envío');
    expect(harness.routeNativeElement!.querySelector('.own-message')).toBeNull();
    expect(
      harness.routeNativeElement!.querySelector<HTMLTextAreaElement>('#dispatch-message')?.readOnly,
    ).toBe(true);

    click('Actualizar encargo');
    (await getRequest(DETAIL)).flush(assignment({ orderState: 'READY' }));
    await harness.fixture.whenStable();
    click('Reintentar envío');
    const retry = await getRequest(MESSAGES, 'POST');
    expect(retry.request.serializeBody()).toEqual(original);
    const receipt = message(3, { ...first.request.body, sender: 'RIDER' });
    retry.flush(receipt);
    await harness.fixture.whenStable();
    expect(text()).toContain('Envío confirmado.');
    expect(text()).not.toContain('Reintentar envío');

    click('Cargar más mensajes');
    const next = await getRequest(MESSAGES);
    expect(next.request.params.get('after')).toBe('1');
    messagePage(next, [message(2, { text: 'Respuesta del cliente' }), receipt]);
    await harness.fixture.whenStable();
    const rendered = harness.routeNativeElement!.querySelectorAll('.message-text');
    expect([...rendered].map((item) => item.textContent)).toEqual([
      html,
      'Respuesta del cliente',
      body,
    ]);

    click('Actualizar mensajes');
    const refresh = await getRequest(MESSAGES);
    expect(refresh.request.params.get('after')).toBe('3');
    refresh.flush({ items: [], nextAfter: 3, hasNext: false });
    await harness.fixture.whenStable();
    expect(localStorage.length + sessionStorage.length).toBe(0);
    expect(TestBed.inject(Router).url).toBe('/turno');
  });

  it('recupera un envío incierto si el servidor ya lo muestra como enviado por el rider', async () => {
    page(await connect(TOKEN, me(), assignment()));
    await harness.fixture.whenStable();
    click('Abrir chat');
    messagePage(await getRequest(MESSAGES));
    await harness.fixture.whenStable();
    submit('Mensaje con respuesta perdida', '#dispatch-message');
    const send = await getRequest(MESSAGES, 'POST');
    send.flush(null, { status: 504, statusText: 'Timeout' });
    await harness.fixture.whenStable();
    expect(text()).toContain('Reintentar envío');

    click('Actualizar mensajes');
    messagePage(await getRequest(MESSAGES), [message(1, send.request.body)], true);
    await harness.fixture.whenStable();
    expect(text()).toContain('Reintentar envío');
    expect(text()).not.toContain('Envío confirmado.');

    click('Cargar más mensajes');
    messagePage(await getRequest(MESSAGES), [
      message(2, { ...send.request.body, sender: 'RIDER' }),
    ]);
    await harness.fixture.whenStable();
    expect(text()).toContain('Envío confirmado.');
    expect(text()).not.toContain('Reintentar envío');
    expect(
      harness.routeNativeElement!.querySelector<HTMLTextAreaElement>('#dispatch-message')?.value,
    ).toBe('');
  });

  it.each(['GET', 'POST'] as const)(
    'vacía el hilo y corta reintentos ante un 404 de %s',
    async (method) => {
      page(await connect(TOKEN, me(), assignment()));
      await harness.fixture.whenStable();
      click('Abrir chat');
      messagePage(await getRequest(MESSAGES), [message(1, { text: 'Hilo anterior' })]);
      await harness.fixture.whenStable();

      submit('Borrador anterior', '#dispatch-message');
      const send = await getRequest(MESSAGES, 'POST');
      const notFound = { status: 404, statusText: 'Not Found' };
      if (method === 'GET') {
        send.error(new ProgressEvent('error'));
        await harness.fixture.whenStable();
        click('Actualizar mensajes');
        (await getRequest(MESSAGES)).flush(null, notFound);
      } else {
        send.flush(null, notFound);
      }
      await harness.fixture.whenStable();
      expect(text()).toContain('El chat ya no está disponible');
      expect(text()).not.toMatch(/Hilo anterior|Reintentar envío/);
      expect(harness.routeNativeElement!.querySelector('#dispatch-message')).toBeNull();

      click('Actualizar encargo');
      (await getRequest(DETAIL)).flush(null, notFound);
      await harness.fixture.whenStable();
      expect(text()).not.toContain('Chat con el cliente');

      click('Actualizar encargo');
      (await getRequest(ACTIVE_ASSIGNMENT)).flush(assignment({ assignmentId: OWN_ID }));
      await harness.fixture.whenStable();
      click('Abrir chat');
      const newThread = await getRequest(`/api/v1/assignments/${OWN_ID}/messages`);
      expect(newThread.request.params.get('after')).toBe('0');
      messagePage(newThread);
      await harness.fixture.whenStable();
      expect(text()).toContain('Aún no hay mensajes.');
      expect(
        harness.routeNativeElement!.querySelector<HTMLTextAreaElement>('#dispatch-message')?.value,
      ).toBe('');
    },
  );

  it('cancela el envío pendiente y retira el hilo al confirmar la entrega', async () => {
    page(await connect(TOKEN, me(), onDelivery()));
    await harness.fixture.whenStable();
    click('Abrir chat');
    messagePage(await getRequest(MESSAGES), [message(1, { text: 'Hilo por cerrar' })]);
    await harness.fixture.whenStable();
    submit('Mensaje en curso', '#dispatch-message');
    const send = await getRequest(MESSAGES, 'POST');

    submit(TEST_PIN, '#dispatch-pin');
    (await getRequest(ASSIGNMENT_ACTIONS, 'POST')).flush(completed());
    await harness.fixture.whenStable();
    expect(send.cancelled).toBe(true);
    expect(text()).toContain('Entrega confirmada.');
    expect(text()).not.toMatch(/Chat con el cliente|Hilo por cerrar|Reintentar envío/);
  });

  it('cancela la consulta al cerrar sesión y no conserva el hilo para la segunda cuenta', async () => {
    page(await connect(TOKEN, me(), assignment()));
    await harness.fixture.whenStable();
    click('Abrir chat');
    messagePage(await getRequest(MESSAGES), [message(1, { text: 'Solo la primera cuenta' })]);
    await harness.fixture.whenStable();
    submit('No se confirmó', '#dispatch-message');
    (await getRequest(MESSAGES, 'POST')).error(new ProgressEvent('error'));
    await harness.fixture.whenStable();
    click('Actualizar mensajes');
    const refresh = await getRequest(MESSAGES);

    click('Cerrar sesión de prueba');
    await harness.fixture.whenStable();
    expect(refresh.cancelled).toBe(true);
    page(
      await connect(
        OTHER_TOKEN,
        me({ userId: SECOND_RIDER }),
        assignment({
          riderId: SECOND_RIDER,
          assignmentId: OWN_ID,
        }),
      ),
    );
    await harness.fixture.whenStable();
    expect(text()).not.toMatch(/Solo la primera cuenta|Reintentar envío/);
    click('Abrir chat');
    const request = await getRequest(`/api/v1/assignments/${OWN_ID}/messages`);
    expect(request.request.headers.get('Authorization')).toBe(`Bearer ${OTHER_TOKEN}`);
    expect(request.request.params.get('after')).toBe('0');
    messagePage(request);
    await harness.fixture.whenStable();
    expect(text()).toContain('Aún no hay mensajes.');
  });

  it.each([
    [401, 'Tu sesión de prueba ha caducado.'],
    [403, 'Tu cuenta ya no tiene permiso de reparto.'],
  ])('borra ofertas, sesión y credenciales al recibir %s', async (status, message) => {
    page(await connect(), [offer()]);
    await harness.fixture.whenStable();
    click('Actualizar ofertas');
    (await getRequest(OFFERS)).flush(null, { status, statusText: 'Access error' });
    await harness.fixture.whenStable();
    expect(TestBed.inject(Router).url).toBe('/invitacion');
    expect(TestBed.inject(DemoRiderSession).dispatch()).toBeNull();
    expect(text()).toContain(message);
    expect(text()).not.toContain('Pedido 201');
    http.expectNone((request) => request.method !== 'GET');
  });
});
