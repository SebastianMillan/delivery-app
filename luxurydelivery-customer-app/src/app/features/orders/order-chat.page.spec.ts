import { provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { ActivatedRoute, convertToParamMap, provideRouter } from '@angular/router';
import { provideIonicAngular } from '@ionic/angular/provide';
import { BehaviorSubject, firstValueFrom } from 'rxjs';
import exchanges from '../../../../../contracts/fixtures/http.json';
import { customerAuthInterceptor } from '../../core/auth/customer-auth';
import { CustomerSession } from '../../core/auth/customer-session';
import { API_BASE_URL } from '../../core/config/api-base-url';
import { AssignmentMessage, MessagePage, SendMessage } from './customer-order-chat';
import { OrderChatPage } from './order-chat.page';

const base = '/test-api';
const original = '00000000-0000-4000-8000-000000000009';
const replacement = '00000000-0000-4000-8000-000000000023';
const sent = exchanges.find(({ name }) => name === 'client-chat-send')!.response
  .body as AssignmentMessage;
const empty: MessagePage = { items: [], nextAfter: 0, hasNext: false };
const notFound = { status: 404, statusText: 'Not Found' };

describe('Chat del pedido', () => {
  let http: HttpTestingController;
  let fixture: ComponentFixture<OrderChatPage>;
  let view: HTMLElement;
  let params: BehaviorSubject<ReturnType<typeof convertToParamMap>>;

  beforeEach(async () => {
    params = new BehaviorSubject(convertToParamMap({ id: '201' }));
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(withInterceptors([customerAuthInterceptor])),
        provideHttpClientTesting(),
        provideIonicAngular({ animated: false }),
        provideRouter([]),
        { provide: API_BASE_URL, useValue: base },
        {
          provide: ActivatedRoute,
          useValue: { paramMap: params, snapshot: { paramMap: params.value } },
        },
      ],
    });
    http = TestBed.inject(HttpTestingController);
    await login('titular');
    fixture = TestBed.createComponent(OrderChatPage);
    view = fixture.nativeElement;
    fixture.componentInstance.ionViewWillEnter();
    TestBed.tick();
  });

  afterEach(() => http.verify());

  async function login(username: string) {
    const request = firstValueFrom(TestBed.inject(CustomerSession).login(username, 'ficticia'));
    http.expectOne({ method: 'POST', url: `${base}/auth/session/customer/login` }).flush({
      accessToken: `token-${username}`,
      expiresAt: new Date(Date.now() + 60_000).toISOString(),
      profile: { username, roles: ['CLIENT'] },
    });
    await request;
  }

  function lookup(order = '201', actor = 'titular') {
    const request = http.expectOne({
      method: 'GET',
      url: `${base}/v1/orders/${order}/chat-assignment`,
    });
    expect(request.request.headers.get('Authorization')).toBe(`Bearer token-${actor}`);
    expect(request.request.cache).toBe('no-store');
    return request;
  }

  function messages(assignment = original, after = 0) {
    const request = http.expectOne({
      method: 'GET',
      url: `${base}/v1/assignments/${assignment}/messages?after=${after}&limit=20`,
    });
    expect(request.request.headers.has('Authorization')).toBe(true);
    expect(request.request.cache).toBe('no-store');
    return request;
  }

  function post() {
    const request = http.expectOne({
      method: 'POST',
      url: `${base}/v1/assignments/${original}/messages`,
    });
    expect(request.request.headers.get('Authorization')).toBe('Bearer token-titular');
    expect(request.request.cache).toBe('no-store');
    return request;
  }

  function open(page = empty) {
    lookup().flush({ assignmentId: original });
    messages().flush(page);
    TestBed.tick();
  }

  function button(label: string) {
    const target = Array.from(view.querySelectorAll('button')).find(
      (item) => item.textContent?.trim() === label,
    );
    if (!target) throw new Error(`Botón no encontrado: ${label}`);
    target.click();
    TestBed.tick();
  }

  function write(text: string) {
    const field = view.querySelector('textarea')!;
    field.value = text;
    field.dispatchEvent(new Event('input'));
    TestBed.tick();
  }

  it('consulta por cursor, conserva el orden y muestra el texto como texto plano', () => {
    open({ items: [sent], nextAfter: 1, hasNext: true });
    button('Cargar más mensajes');
    lookup().flush({ assignmentId: original });
    const rider = {
      ...sent,
      messageId: original,
      sequence: 2,
      sender: 'RIDER' as const,
      text: '<img src=x>',
    };
    messages(original, 1).flush({ items: [rider], nextAfter: 2, hasNext: false });
    TestBed.tick();
    expect(Array.from(view.querySelectorAll('li strong'), (item) => item.textContent)).toEqual([
      'Tú',
      'Repartidor',
    ]);
    expect(view.textContent).toContain('<img src=x>');
    expect(view.querySelector('li img')).toBeNull();
    button('Consultar mensajes');
    lookup().flush({ assignmentId: original });
    messages(original, 2).flush({ ...empty, nextAfter: 2 });
  });

  it('solo confirma tras respuesta y reintenta con el UUID y texto exactos, sin duplicar la lectura', () => {
    open();
    const text = '  Timbre averiado.\nSube al segundo.  ';
    write(text);
    button('Enviar mensaje');
    lookup().flush({ assignmentId: original });
    const first = post();
    const body = first.request.body as SendMessage;
    expect(body.text).toBe(text);
    expect(body.clientMessageId).toMatch(/^[a-f0-9-]{36}$/);
    expect(view.querySelectorAll('li')).toHaveLength(0);
    first.error(new ProgressEvent('error'));
    TestBed.tick();
    expect(view.querySelector('textarea')?.readOnly).toBe(true);
    expect(view.textContent).toContain('No pudimos confirmar el envío');

    button('Reintentar envío');
    lookup().flush({ assignmentId: original });
    const attempt = post();
    expect(attempt.request.body).toEqual(body);
    const persisted = { ...sent, ...body };
    attempt.flush(persisted);
    TestBed.tick();
    expect(view.textContent).toContain('Mensaje enviado');
    expect(view.querySelector('textarea')?.value).toBe('');
    button('Consultar mensajes');
    lookup().flush({ assignmentId: original });
    messages().flush({ items: [persisted], nextAfter: 1, hasNext: false });
    TestBed.tick();
    expect(view.querySelectorAll('li')).toHaveLength(1);
  });

  it('tras un 404 de envío elimina el hilo y abre la asignación nueva sin reenviar', () => {
    open({ items: [sent], nextAfter: 1, hasNext: false });
    write('Solo para el repartidor anterior');
    button('Enviar mensaje');
    lookup().flush({ assignmentId: original });
    post().flush(null, notFound);
    TestBed.tick();
    expect(view.querySelector('li')).toBeNull();
    expect(view.querySelector('textarea')).toBeNull();
    lookup().flush({ assignmentId: replacement });
    messages(replacement).flush(empty);
    TestBed.tick();
    expect(view.textContent).toContain('Cambió la asignación');
    expect(view.querySelector('textarea')?.value).toBe('');
    expect(view.querySelector('li')).toBeNull();
  });

  it('tras un 404 de lectura reconsulta por pedido y mantiene cerrado el chat si ya no está disponible', () => {
    open({ items: [sent], nextAfter: 1, hasNext: false });
    write('Un borrador');
    button('Consultar mensajes');
    lookup().flush({ assignmentId: original });
    messages(original, 1).flush(null, notFound);
    lookup().flush(null, notFound);
    TestBed.tick();
    expect(view.textContent).toContain('No hay un chat activo');
    expect(view.querySelector('li')).toBeNull();
    expect(view.querySelector('textarea')).toBeNull();
  });

  it('no usa un reintento incierto si la consulta descubre otra asignación', () => {
    open();
    write('Texto reservado al hilo anterior');
    button('Enviar mensaje');
    lookup().flush({ assignmentId: original });
    post().flush(null, { status: 503, statusText: 'Unavailable' });
    TestBed.tick();
    button('Reintentar envío');
    lookup().flush({ assignmentId: replacement });
    messages(replacement).flush(empty);
    TestBed.tick();
    expect(view.textContent).not.toContain('No pudimos confirmar');
    expect(view.querySelector('textarea')?.value).toBe('');
  });

  it('cancela consultas al cambiar de sesión o pedido y destruye el DOM privado al salir', async () => {
    open({ items: [sent], nextAfter: 1, hasNext: false });
    button('Consultar mensajes');
    const old = lookup();
    await login('otro-cliente');
    TestBed.tick();
    expect(old.cancelled).toBe(true);
    expect(view.textContent).not.toContain(sent.text);
    const other = lookup('201', 'otro-cliente');
    params.next(convertToParamMap({ id: '202' }));
    TestBed.tick();
    expect(other.cancelled).toBe(true);
    lookup('202', 'otro-cliente').flush({ assignmentId: replacement });
    messages(replacement).flush({ items: [sent], nextAfter: 1, hasNext: false });
    TestBed.tick();
    write('Borrador de otro pedido');
    fixture.changeDetectorRef.detach();
    fixture.componentInstance.ionViewWillLeave();
    expect(view.querySelector('textarea')).toBeNull();
    expect(view.textContent).not.toContain(sent.text);
  });

  it('rechaza blancos, controles y más de 1000 puntos de código, sin recortar emoji válidos', () => {
    open();
    for (const text of [' \t\n', '\x7F', '🙂'.repeat(1001)]) {
      write(text);
      button('Enviar mensaje');
      expect(view.querySelector('textarea')?.getAttribute('aria-invalid')).toBe('true');
    }
    http.expectNone(`${base}/v1/orders/201/chat-assignment`);
    const text = '🙂'.repeat(1000);
    write(text);
    button('Enviar mensaje');
    lookup().flush({ assignmentId: original });
    const request = post();
    expect(request.request.body.text).toBe(text);
    request.flush({ ...sent, ...request.request.body });
  });
});
