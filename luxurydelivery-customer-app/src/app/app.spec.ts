import { provideLocationMocks } from '@angular/common/testing';
import { provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter, Router } from '@angular/router';
import { provideIonicAngular } from '@ionic/angular/provide';
import { firstValueFrom } from 'rxjs';
import { App } from './app';
import { routes } from './app.routes';
import { customerAuthInterceptor } from './core/auth/customer-auth';
import { CustomerSession } from './core/auth/customer-session';
import { EMPTY_CART } from './features/cart/customer-cart';
import { CustomerRestaurant } from './features/discover/customer-restaurant';
import { CustomerOrders } from './features/orders/customer-orders';

describe('App', () => {
  beforeEach(() => {
    localStorage.removeItem('luxury-delivery.postal-code');
    TestBed.configureTestingModule({
      imports: [App],
      providers: [
        provideIonicAngular({ animated: false }),
        provideHttpClient(withInterceptors([customerAuthInterceptor])),
        provideHttpClientTesting(),
        provideRouter(routes),
        provideLocationMocks(),
      ],
    });
  });

  it('sends a guest to login before loading the cart', async () => {
    const fixture = TestBed.createComponent(App);
    const http = TestBed.inject(HttpTestingController);
    const router = TestBed.inject(Router);
    fixture.detectChanges();
    const refresh = http.expectOne('/api/auth/session/refresh');
    expect(refresh.request.withCredentials).toBe(true);
    refresh.flush(null, { status: 401, statusText: 'Unauthorized' });

    await router.navigateByUrl('/carrito');
    await fixture.whenStable();

    expect(router.url).toBe('/login?returnUrl=%2Fcarrito');
    expect(fixture.nativeElement.querySelector('h1')?.textContent).toContain('Iniciar sesión');
    http.verify();
  });

  it('renews a rejected token and repeats the checkout with the same revision and quote', async () => {
    const http = TestBed.inject(HttpTestingController);
    const session = TestBed.inject(CustomerSession);
    const profile = { username: 'demo.catalogo', fullName: 'Cliente', roles: ['CLIENT'] };
    const expiresAt = new Date(Date.now() + 60_000).toISOString();
    const login = firstValueFrom(session.login('demo.catalogo', 'clave-de-prueba'));
    http
      .expectOne('/api/auth/session/customer/login')
      .flush({ profile, expiresAt, accessToken: 'expired' });
    await login;

    const request = {
      requestId: '4fd12bc9-e599-4dcf-97eb-484331d641bf',
      quoteKey: 'a'.repeat(64),
      cart: {
        restaurantId: 101,
        items: [{ productId: 101, quantity: 2 }],
        deliveryAddress: {
          street: 'Calle de prueba',
          city: 'Sevilla',
          postalCode: '41001',
          instructions: '',
        },
      },
    };
    const checkout = firstValueFrom(TestBed.inject(CustomerOrders).checkout(request));
    const initially = http.expectOne('/api/orders/from-cart');
    expect(initially.request.headers.get('Authorization')).toBe('Bearer expired');
    initially.flush(null, { status: 401, statusText: 'Unauthorized' });
    http
      .expectOne('/api/auth/session/refresh')
      .flush({ profile, expiresAt, accessToken: 'renewed' });

    const retried = http.expectOne('/api/orders/from-cart');
    expect(retried.request.headers.get('Authorization')).toBe('Bearer renewed');
    expect(retried.request.body).toEqual(initially.request.body);
    retried.flush({ id: 1000 });
    expect((await checkout).id).toBe(1000);
    http.verify();
  });

  it('validates the postal code and loads the public catalog only on submit', async () => {
    const fixture = TestBed.createComponent(App);
    const http = TestBed.inject(HttpTestingController);
    const app: HTMLElement = fixture.nativeElement;
    fixture.detectChanges();
    http
      .expectOne('/api/auth/session/refresh')
      .flush(null, { status: 401, statusText: 'Unauthorized' });
    await TestBed.inject(Router).navigateByUrl('/');
    await fixture.whenStable();

    expect(app.querySelector('h1')?.textContent).toContain('Explorar');
    const form = app.querySelector('form')!;
    const input = app.querySelector<HTMLInputElement>('#postal-code')!;
    form.requestSubmit();
    await fixture.whenStable();
    expect(app.querySelector('#postal-error')?.textContent).toContain('5 cifras');
    http.expectNone(() => true);

    input.value = '08001';
    input.dispatchEvent(new Event('input'));
    await fixture.whenStable();
    form.requestSubmit();
    const request = http.expectOne('/api/catalog/nearby?postalCode=08001');
    expect(request.request.headers.has('Authorization')).toBe(false);
    request.flush([]);

    await fixture.whenStable();
    expect(app.querySelector('[role="status"]')?.textContent).toContain(
      'Aún no hay restaurantes que repartan en 08001',
    );
    http.verify();
  });

  it('updates quantities from the menu using the latest cart revision, including removal at zero', async () => {
    const fixture = TestBed.createComponent(App);
    const http = TestBed.inject(HttpTestingController);
    const app: HTMLElement = fixture.nativeElement;
    const product = { id: 11, name: 'Margherita', price: 15, category: 'Pizzas', allergens: [] };
    const cart = {
      revision: 'v1',
      restaurantId: 1,
      restaurantName: 'Forno de Triana',
      postalCode: '41001',
      subtotal: 15,
      items: [
        {
          productId: 11,
          name: product.name,
          quantity: 1,
          unitPrice: 15,
          subtotal: 15,
          available: true,
        },
      ],
    };
    fixture.detectChanges();
    http.expectOne('/api/auth/session/refresh').flush({
      accessToken: 'active',
      expiresAt: new Date(Date.now() + 60_000).toISOString(),
      profile: { username: 'demo.catalogo', fullName: 'Cliente', roles: ['CLIENT'] },
    });

    await TestBed.inject(Router).navigateByUrl('/restaurantes/1?cp=41001');
    http
      .expectOne('/api/catalog/nearby?postalCode=41001')
      .flush([{ id: 1, name: 'Forno de Triana', open: true, leadMinutes: 25, menu: [product] }]);
    http.expectOne('/api/cart').flush(cart);
    await fixture.whenStable();

    const button = (label: string) =>
      app.querySelector<HTMLButtonElement>(`button[aria-label="${label}"]`)!;
    button('Aumentar cantidad de Margherita').click();
    await Promise.resolve();
    const added = http.expectOne({ method: 'POST', url: '/api/cart/items' });
    expect(added.request.body).toEqual({ restaurantId: 1, productId: 11 });
    const twoUnits = { ...cart, revision: 'v2', items: [{ ...cart.items[0], quantity: 2 }] };
    added.flush(twoUnits);
    await fixture.whenStable();

    button('Reducir cantidad de Margherita').click();
    await Promise.resolve();
    const reduced = http.expectOne({ method: 'PUT', url: '/api/cart/items/11' });
    expect(reduced.request.body).toEqual({ revision: 'v2', quantity: 1 });
    reduced.flush({ ...cart, revision: 'v3' });
    await fixture.whenStable();

    button('Quitar Margherita').click();
    await Promise.resolve();
    const removed = http.expectOne({ method: 'PUT', url: '/api/cart/items/11' });
    expect(removed.request.body).toEqual({ revision: 'v3', quantity: 0 });
    removed.flush(EMPTY_CART);
    await fixture.whenStable();
    expect(button('Añadir Margherita al carrito').disabled).toBe(false);
    expect(button('Quitar Margherita')).toBeNull();
    http.verify();
  });

  it('distinguishes orders in progress from blocked and final orders in the profile', async () => {
    const fixture = TestBed.createComponent(App);
    const http = TestBed.inject(HttpTestingController);
    const app: HTMLElement = fixture.nativeElement;
    fixture.detectChanges();
    http.expectOne('/api/auth/session/refresh').flush({
      accessToken: 'active',
      expiresAt: new Date(Date.now() + 60_000).toISOString(),
      profile: { username: 'demo.catalogo', fullName: 'Cliente', roles: ['CLIENT'] },
    });

    await TestBed.inject(Router).navigateByUrl('/perfil');
    const summary = {
      restaurantName: 'Forno de Triana',
      total: 15,
      currency: 'EUR',
      dateTime: '2026-12-15T12:00:00Z',
    };
    http.expectOne('/api/orders?page=0').flush({
      content: [
        { ...summary, id: 1, stateOrder: 'IN_KITCHEN', incidentOpen: false },
        { ...summary, id: 2, stateOrder: 'ON_DELIVERY', incidentOpen: true },
        { ...summary, id: 3, stateOrder: 'DELIVERED', incidentOpen: false },
      ],
      page: { number: 0, totalPages: 1 },
    });
    await fixture.whenStable();

    const orderLink = (id: number) => app.querySelector(`[href="/pedidos/${id}"]`)!;
    expect(orderLink(1).classList.contains('border-l-gold')).toBe(true);
    expect(orderLink(1).textContent).toContain('En curso');
    expect(orderLink(2).classList.contains('border-l-gold')).toBe(false);
    expect(orderLink(2).textContent).toContain('Con incidencia');
    expect(orderLink(3).classList.contains('border-l-gold')).toBe(false);
    expect(orderLink(3).textContent).toContain('Entregado');
    http.verify();
  });

  it('filters the saved zone and opens the complete menu only on the restaurant route', async () => {
    localStorage.setItem('luxury-delivery.postal-code', '41001');
    const fixture = TestBed.createComponent(App);
    const http = TestBed.inject(HttpTestingController);
    fixture.detectChanges();
    http
      .expectOne('/api/auth/session/refresh')
      .flush(null, { status: 401, statusText: 'Unauthorized' });
    const router = TestBed.inject(Router);
    await router.navigateByUrl('/');

    const pizza: CustomerRestaurant = {
      id: 1,
      name: 'Forno de Triana',
      description: null,
      location: 'Sevilla',
      cuisine: 'Pizza napolitana',
      image: null,
      rating: 4.8,
      open: true,
      deliveryFee: null,
      leadMinutes: 25,
      menu: [
        {
          id: 11,
          name: 'Margherita de búfala',
          description: null,
          category: 'Pizzas',
          image: null,
          price: 15.5,
          allergens: ['Gluten'],
        },
        {
          id: 12,
          name: 'Tiramisú',
          description: null,
          category: 'Postres',
          image: null,
          price: 7,
          allergens: [],
        },
      ],
    };
    http.expectOne('/api/catalog/nearby?postalCode=41001').flush([
      pizza,
      { ...pizza, id: 2, name: 'Forno del Río', open: false },
      {
        ...pizza,
        id: 3,
        name: 'Koi del Sur',
        cuisine: 'Cocina japonesa',
        menu: pizza.menu.map((item) => ({ ...item, price: 35 })),
      },
      { ...pizza, id: 4, cuisine: 'Cocina japonesa', leadMinutes: null },
      { ...pizza, id: 5, cuisine: 'Cocina japonesa', rating: 4.2 },
      { ...pizza, id: 6, cuisine: 'Cocina japonesa', menu: [] },
    ]);
    await Promise.resolve();
    await fixture.whenStable();

    const app: HTMLElement = fixture.nativeElement;
    const cards = () =>
      [...app.querySelectorAll('article')].map((card) => card.getAttribute('aria-labelledby'));
    const filter = (label: string) =>
      [...app.querySelectorAll('button')].find((button) => button.textContent?.trim() === label)!;
    const filterButton = app.querySelector<HTMLButtonElement>(
      '[aria-controls="restaurant-filters"]',
    )!;
    const panel = app.querySelector<HTMLFormElement>('#restaurant-filters')!;
    expect((app.querySelector('#postal-code') as HTMLInputElement).value).toBe('41001');
    const allCards = [
      'restaurant-1',
      'restaurant-2',
      'restaurant-3',
      'restaurant-4',
      'restaurant-5',
      'restaurant-6',
    ];
    expect(cards()).toEqual(allCards);
    expect(panel.hidden).toBe(true);

    filter('Pizza napolitana').click();
    await fixture.whenStable();
    expect(filter('Pizza napolitana').getAttribute('aria-pressed')).toBe('true');
    expect(cards()).toEqual(['restaurant-1', 'restaurant-2']);

    filter('Todas').click();
    filterButton.click();
    await fixture.whenStable();
    expect(panel.hidden).toBe(false);
    app.querySelector<HTMLInputElement>('#filter-open')!.click();
    for (const [id, value] of [
      ['filter-price', '15'],
      ['filter-delivery', '30'],
      ['filter-rating', '4.5'],
    ]) {
      const select = app.querySelector<HTMLSelectElement>(`#${id}`)!;
      select.value = value;
      select.dispatchEvent(new Event('input'));
    }
    await fixture.whenStable();
    expect(cards()).toEqual(allCards);
    panel.requestSubmit();
    await fixture.whenStable();
    expect(panel.hidden).toBe(true);
    expect(filterButton.textContent).toContain('4');
    expect(cards()).toEqual(['restaurant-1']);

    filter('Cocina japonesa').click();
    await fixture.whenStable();
    expect(cards()).toEqual([]);
    filter('Quitar filtros').click();
    await fixture.whenStable();
    expect(cards()).toEqual(allCards);

    expect(app.querySelector('app-discover')?.textContent).not.toContain('Margherita de búfala');
    const restaurantLink = app.querySelector<HTMLAnchorElement>('article a')!;
    expect(restaurantLink.getAttribute('href')).toBe('/restaurantes/1?cp=41001');
    restaurantLink.click();
    await fixture.whenStable();
    expect(router.url).toBe('/restaurantes/1?cp=41001');
    const menuPage = app.querySelector('app-restaurant');
    expect(menuPage?.querySelector('h1')?.textContent).toContain('Forno de Triana');
    expect(menuPage?.textContent).toContain('Margherita de búfala');
    expect(menuPage?.textContent).toContain('Tiramisú');
    http.verify();
  });
});
