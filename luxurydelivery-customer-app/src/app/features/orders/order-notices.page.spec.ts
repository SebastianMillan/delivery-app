import { registerLocaleData } from '@angular/common';
import { provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import localeEs from '@angular/common/locales/es';
import { LOCALE_ID } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter, Router } from '@angular/router';
import { provideIonicAngular } from '@ionic/angular/provide';
import { firstValueFrom } from 'rxjs';
import { vi } from 'vitest';
import exchanges from '../../../../../contracts/fixtures/http.json';
import type { components } from '../../../../../contracts/generated/api-v1';
import { customerAuthInterceptor } from '../../core/auth/customer-auth';
import { CustomerSession } from '../../core/auth/customer-session';
import { API_BASE_URL } from '../../core/config/api-base-url';
import { OrderNoticesPage } from './order-notices.page';

type NoticePage = components['schemas']['OrderNoticePage'];
const base = '/test-api';
const noticesUrl = `${base}/v1/notifications`;
const fixtures = exchanges
  .filter((exchange) => exchange.operationId === 'listMyOrderNotices')
  .map((exchange) => exchange.response.body as NoticePage);
const empty = { ...fixtures[0], items: [], hasNext: false };

describe('Avisos de pedidos', () => {
  let http: HttpTestingController;
  let fixture: ComponentFixture<OrderNoticesPage>;
  let view: HTMLElement;

  beforeEach(async () => {
    registerLocaleData(localeEs);
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(withInterceptors([customerAuthInterceptor])),
        provideHttpClientTesting(),
        provideIonicAngular({ animated: false }),
        provideRouter([]),
        { provide: API_BASE_URL, useValue: base },
        { provide: LOCALE_ID, useValue: 'es-ES' },
      ],
    });
    http = TestBed.inject(HttpTestingController);
    await login('titular');
    fixture = TestBed.createComponent(OrderNoticesPage);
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

  function expectPage(page: number, username = 'titular') {
    const request = http.expectOne({ method: 'GET', url: `${noticesUrl}?page=${page}` });
    expect(request.request.params.keys()).toEqual(['page']);
    expect(request.request.headers.get('Authorization')).toBe(`Bearer token-${username}`);
    expect(request.request.cache).toBe('no-store');
    return request;
  }

  function button(label: string) {
    const match = [...view.querySelectorAll('button')].find(
      (item) => item.textContent?.trim() === label,
    );
    if (!match) throw new Error(`Botón no encontrado: ${label}`);
    return match;
  }

  it('mantiene el orden de MSG-01, enlaza al pedido y recarga desde la primera página', async () => {
    expect(view.textContent).toContain('Cargando avisos');
    expectPage(0).flush(fixtures[0]);
    await fixture.whenStable();

    expect(Array.from(view.querySelectorAll('li strong'), (item) => item.textContent)).toEqual([
      'Entregado',
      'En reparto',
      'Listo para recoger',
    ]);
    expect(view.querySelector('li a')?.getAttribute('href')).toBe('/pedidos/201');
    expect(view.querySelector('time')?.dateTime).toBe(fixtures[0].items[0].occurredAt);

    button('Siguiente').click();
    TestBed.tick();
    expectPage(1).flush(fixtures[1]);
    await fixture.whenStable();
    expect(view.textContent).toContain('Página 2');
    expect(view.textContent).toContain('En preparación');
    expect(button('Siguiente').disabled).toBe(true);

    button('Anterior').click();
    TestBed.tick();
    expectPage(0).flush(fixtures[0]);
    await fixture.whenStable();
    button('Siguiente').click();
    TestBed.tick();
    expectPage(1).flush(fixtures[1]);
    await fixture.whenStable();

    button('Recargar avisos').click();
    TestBed.tick();
    expectPage(0).flush(empty);
    await fixture.whenStable();
    expect(view.textContent).toContain('Aún no tienes avisos');
    expect(view.querySelectorAll('li')).toHaveLength(0);
  });

  it('distingue un fallo recuperable de un 403 y retira la página anterior', async () => {
    expectPage(0).flush(fixtures[0]);
    await fixture.whenStable();
    button('Recargar avisos').click();
    TestBed.tick();
    expect(view.querySelectorAll('li')).toHaveLength(0);
    expectPage(0).flush(null, { status: 503, statusText: 'Unavailable' });
    await fixture.whenStable();
    expect(view.querySelector('[role=alert]')?.textContent).toContain('No se pudieron cargar');

    button('Recargar avisos').click();
    TestBed.tick();
    expectPage(0).flush(null, { status: 403, statusText: 'Forbidden' });
    await fixture.whenStable();
    expect(view.querySelector('[role=alert]')?.textContent).toContain('no tiene acceso');
    expect(view.querySelectorAll('li')).toHaveLength(0);
    expect(TestBed.inject(CustomerSession).profile()?.username).toBe('titular');
    http.expectNone(`${base}/auth/session/refresh`);
  });

  it('renueva un 401 y, si la sesión ya no se recupera, vuelve a login con el aviso', async () => {
    const router = TestBed.inject(Router);
    vi.spyOn(router, 'url', 'get').mockReturnValue('/avisos');
    const navigate = vi.spyOn(router, 'navigate').mockResolvedValue(true);
    expectPage(0).flush(null, { status: 401, statusText: 'Unauthorized' });
    http.expectOne(`${base}/auth/session/refresh`).flush({
      accessToken: 'token-renovado',
      expiresAt: new Date(Date.now() + 60_000).toISOString(),
      profile: { username: 'titular', roles: ['CLIENT'] },
    });
    expectPage(0, 'renovado').flush(fixtures[0]);
    await fixture.whenStable();
    expect(view.querySelectorAll('li')).toHaveLength(fixtures[0].items.length);

    button('Recargar avisos').click();
    TestBed.tick();
    expectPage(0, 'renovado').flush(null, { status: 401, statusText: 'Unauthorized' });
    http
      .expectOne(`${base}/auth/session/refresh`)
      .flush(null, { status: 401, statusText: 'Unauthorized' });
    await fixture.whenStable();
    expect(navigate).toHaveBeenCalledWith(['/login'], {
      queryParams: { returnUrl: '/avisos', sessionExpired: '1' },
    });
    expect(view.textContent).toContain('Tu sesión ha caducado');
    expect(view.querySelectorAll('li')).toHaveLength(0);
  });

  it('cancela lecturas al cambiar de cuenta o salir de la vista, y vuelve a empezar', async () => {
    expectPage(0).flush(fixtures[0]);
    await fixture.whenStable();
    button('Siguiente').click();
    TestBed.tick();
    const oldRequest = expectPage(1);

    await login('otra-cuenta');
    TestBed.tick();
    expect(oldRequest.cancelled).toBe(true);
    expect(view.querySelectorAll('li')).toHaveLength(0);
    const pending = expectPage(0, 'otra-cuenta');

    fixture.componentInstance.ionViewWillLeave();
    TestBed.tick();
    expect(pending.cancelled).toBe(true);
    expect(view.querySelectorAll('li')).toHaveLength(0);
    fixture.componentInstance.ionViewWillEnter();
    TestBed.tick();
    expectPage(0, 'otra-cuenta').flush(empty);
    await fixture.whenStable();
    expect(view.textContent).toContain('Aún no tienes avisos');
  });
});
