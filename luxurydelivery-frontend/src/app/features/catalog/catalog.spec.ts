import {
  HttpBackend, HttpErrorResponse, HttpRequest, HttpResponse, provideHttpClient, withInterceptors,
} from '@angular/common/http';
import { TestBed } from '@angular/core/testing';
import { provideRouter, Router } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { firstValueFrom, of, Subject, throwError } from 'rxjs';
import { routes } from '../../app.routes';
import { authInterceptor } from '../../core/interceptors/auth-interceptor';
import { errorInterceptor } from '../../core/interceptors/error-interceptor';
import { UserRole } from '../../core/models/user';
import { Auth } from '../../core/services/auth';
import { API_BASE_URL } from '../../core/tokens/api-base-url.token';
import { CatalogProduct, CreateDish, PublicationStatus } from './catalog-api';

const catalogUrl = '/api/v1/catalog/restaurants';
const secondSiteId = '9007199254740993';
const products = (site = '101') => `${catalogUrl}/${site}/products`;
const product: CatalogProduct = {
  productId: '9007199254740995', name: 'Tortilla de la casa', categoryId: '305',
  active: true, status: 'DRAFT', allergens: ['Huevo'],
};

function productPage(items: CatalogProduct[], page = 0, hasNext = false) {
  return { items, page, size: 20, hasNext };
}

describe('Carta por sede', () => {
  let harness: RouterTestingHarness;
  let requests: HttpRequest<unknown>[];
  let roles: UserRole[];
  let memberships: { restaurantId: string; permissions: string[] }[];
  let saveError: HttpErrorResponse | undefined;
  let status: PublicationStatus;
  let delayedPage: Subject<HttpResponse<unknown>> | undefined;
  let draftExists: boolean;

  beforeEach(() => {
    requests = [];
    roles = ['EMPLOYEE'];
    memberships = [
      { restaurantId: '101', permissions: ['catalog:admin'] },
      { restaurantId: secondSiteId, permissions: ['catalog:admin'] },
      { restaurantId: '103', permissions: ['orders:kitchen'] },
    ];
    status = 'DRAFT';
    delayedPage = undefined;
    saveError = undefined;
    draftExists = true;
    TestBed.configureTestingModule({
      providers: [
        provideRouter(routes),
        provideHttpClient(withInterceptors([errorInterceptor, authInterceptor])),
        { provide: API_BASE_URL, useValue: '/api' },
        { provide: HttpBackend, useValue: { handle } },
      ],
    });
  });

  function handle(request: HttpRequest<unknown>) {
    requests.push(request);
    const respond = (body: unknown, status = 200) => of(new HttpResponse({ body, status }));
    switch (request.url) {
      case '/api/auth/session/refresh':
        return throwError(() => new HttpErrorResponse({ status: 401 }));
      case '/api/auth/session/login':
        return respond({
          accessToken: 'fixture-token', expiresAt: '2099-01-01T00:00:00Z',
          profile: { username: 'fixture', fullName: 'Operador de prueba', roles },
        });
      case '/api/v1/me':
        return respond({ userId: '108', permissions: ['platform:admin'], memberships });
      case '/api/restaurant/101':
        return respond({ name: 'Bruma de Luna', active: true, categoryDTOList: [{ id: 305, name: 'Temporada', activate: true }] });
      case `/api/restaurant/${secondSiteId}`:
        return respond({ name: 'Marea de Sal', active: true, categoryDTOList: [{ id: 306, name: 'Lonja', activate: true }] });
      case '/api/allergen':
        return respond([{ id: 401, name: 'Huevo', active: true }, { id: 402, name: 'Soja', active: false }]);
      case products():
        if (request.params.get('search') === 'lenta' && delayedPage) return delayedPage;
        if (request.params.get('page') === '1') return respond(productPage([], 1));
        return respond(productPage(draftExists ? [{ ...product, status }] : [], 0, !request.params.get('search')));
      case products(secondSiteId):
        return respond(productPage([{ ...product, name: 'Lubina', categoryId: '306' }]));
      case `${catalogUrl}/101/dishes`:
        if (saveError) return throwError(() => saveError);
        draftExists = true;
        return respond(product, 201);
      case `${products()}/${product.productId}/publication`:
        if (saveError) return throwError(() => saveError);
        status = (request.body as { status: PublicationStatus }).status;
        return respond({ ...product, status });
      default:
        throw new Error(`Petición inesperada: ${request.method} ${request.url}`);
    }
  }

  async function open(path: string, authenticated = true): Promise<void> {
    if (authenticated) await firstValueFrom(TestBed.inject(Auth).login('fixture', 'fixture'));
    harness = await RouterTestingHarness.create(path);
    harness.fixture.autoDetectChanges();
    await harness.fixture.whenStable();
  }

  function content(): string {
    harness.detectChanges();
    return harness.routeNativeElement?.textContent ?? '';
  }

  function enterValue(selector: string, value: string): void {
    const control = harness.routeNativeElement!.querySelector<HTMLInputElement | HTMLSelectElement>(selector)!;
    control.value = value;
    control.dispatchEvent(new Event(control instanceof HTMLSelectElement ? 'change' : 'input'));
    harness.detectChanges();
  }

  function click(label: string): void {
    const button = Array.from(harness.routeNativeElement!.querySelectorAll('button'))
      .find((candidate) => candidate.textContent?.trim() === label);
    expect(button).withContext(label).toBeDefined();
    button!.click();
    harness.detectChanges();
  }

  it('conserva el guard de sesión al abrir /carta directamente', async () => {
    await open('/carta', false);
    expect(TestBed.inject(Router).url).toBe('/login?returnUrl=%2Fcarta');
    expect(requests.map(({ url }) => url)).toEqual(['/api/auth/session/refresh']);
  });

  it('permite administrar la carta a un EMPLOYEE sin abrir el panel legado', async () => {
    await open('/carta');
    expect(content()).toContain('Tortilla de la casa');
    expect(content()).not.toContain('Vista general');
    expect(requests.filter(({ url }) => url === '/api/v1/me').length).toBe(1);
    expect(requests.find(({ url }) => url === '/api/v1/me')?.headers.get('Authorization')).toBe('Bearer fixture-token');

    await harness.navigateByUrl('/management/product');
    expect(TestBed.inject(Router).url).toBe('/profile');
    expect(harness.routeNativeElement?.querySelector('a[href="/carta"]')).not.toBeNull();
  });

  it('conserva la navegación legacy y no concede carta a plataforma sin permiso local', async () => {
    roles = ['ADMIN'];
    memberships = [{ restaurantId: '101', permissions: ['orders:kitchen'] }];
    await open('/carta');
    expect(TestBed.inject(Router).url).toBe('/dashboard');
    expect(content()).toContain('Vista general');
    expect(harness.routeNativeElement?.querySelector('nav a[href="/carta"]')).toBeNull();
    expect(requests.some(({ url }) => url.startsWith(catalogUrl))).toBeFalse();
  });

  it('pagina, busca y cancela la respuesta anterior al elegir otra sede efectiva', async () => {
    await open('/carta');
    click('Siguiente');
    expect(requests.at(-1)?.params.get('page')).toBe('1');
    click('Anterior');
    delayedPage = new Subject();
    enterValue('#catalog-search', ' lenta ');
    click('Buscar');
    expect(requests.at(-1)?.params.get('search')).toBe('lenta');

    enterValue('#catalog-site', secondSiteId);
    expect(content()).toContain('Lubina');
    expect(requests.at(-1)?.url).toBe(products(secondSiteId));
    expect(requests.at(-1)?.params.has('search')).toBeFalse();
    expect(delayedPage.observed).toBeFalse();
    expect(requests.some(({ url }) => url.includes('/103'))).toBeFalse();
  });

  it('crea el borrador con céntimos y modifica los tres estados para su sede', async () => {
    draftExists = false;
    await open('/carta');
    enterValue('#dish-name', 'Tortilla de la casa');
    enterValue('#dish-price', '12,05');
    enterValue('#dish-category', '305');
    harness.routeNativeElement!.querySelector<HTMLInputElement>('#dish-allergen-401')!.click();
    expect(harness.routeNativeElement!.querySelector('#dish-allergen-402')).toBeNull();
    click('Guardar borrador');
    const creation = requests.find(({ url }) => url === `${catalogUrl}/101/dishes`);
    const expectedDish: CreateDish = {
      name: 'Tortilla de la casa', description: null, priceMinorUnits: 1205,
      categoryId: '305', allergenIds: ['401'], portion: 'FULL',
    };
    expect(creation?.method).toBe('POST');
    expect(creation?.body).toEqual(expectedDish);
    expect(content()).toContain('Borrador guardado');

    for (const [label, expectedStatus] of [
      ['Publicar', 'PUBLISHED'], ['Pausar', 'PAUSED'], ['Marcar agotado', 'SOLD_OUT'],
    ]) {
      click(label);
      expect(requests.at(-1)?.url).toBe(`${products()}/${product.productId}/publication`);
      expect(requests.at(-1)?.body).toEqual({ status: expectedStatus });
    }
    expect(content()).toContain('Agotado');
  });

  it('presenta errores de campo y relee la carta ante conflicto', async () => {
    await open('/carta');
    enterValue('#dish-name', 'Tortilla de la casa');
    enterValue('#dish-price', '12.05');
    enterValue('#dish-category', '305');
    saveError = new HttpErrorResponse({ status: 400, error: { fields: { priceMinorUnits: ['Inválido'] } } });
    click('Guardar borrador');
    expect(content()).toContain('Revisa el precio.');
    expect(harness.routeNativeElement!.querySelector('#dish-price')?.getAttribute('aria-invalid')).toBe('true');
    expect(harness.routeNativeElement!.querySelector<HTMLInputElement>('#dish-price')?.value).toBe('12.05');

    saveError = new HttpErrorResponse({ status: 409 });
    click('Publicar');
    expect(content()).toContain('Revisa la carta actualizada.');
    expect(requests.at(-1)?.url).toBe(products());
    expect(content()).toContain('Borrador');
  });
});
