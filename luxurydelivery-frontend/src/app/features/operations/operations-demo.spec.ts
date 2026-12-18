import { TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { of } from 'rxjs';
import { routes } from '../../app.routes';
import { Auth } from '../../core/services/auth';
import { API_BASE_URL } from '../../core/tokens/api-base-url.token';
import { Login } from '../auth/login/login';
import { operationsDemoRoutes } from './operations-demo.routes.enabled';
import { OperationsBoard } from './pages/operations-board/operations-board';
import { OperationsMock } from './services/operations-mock';

const kitchenUrl = '/demo/operations/kitchen';
const dispatchUrl = '/demo/operations/dispatch';

describe('Demo de operaciones', () => {
  let harness: RouterTestingHarness;
  let restoreSession: jasmine.Spy;

  async function setup(demoEnabled: boolean): Promise<void> {
    restoreSession = jasmine.createSpy('restore').and.returnValue(of(null));
    TestBed.configureTestingModule({
      providers: [
        provideRouter(demoEnabled ? [...operationsDemoRoutes, ...routes] : routes),
        { provide: Auth, useValue: { restore: restoreSession } },
        { provide: API_BASE_URL, useValue: '/api' },
      ],
    });
    harness = await RouterTestingHarness.create();
    harness.fixture.autoDetectChanges();
  }

  function button(label: string): HTMLButtonElement {
    const buttons = harness.routeNativeElement!.querySelectorAll('button');
    const element = Array.from(buttons).find((candidate) => candidate.textContent?.trim() === label);
    if (!element) {
      throw new Error(`No se encontró el botón «${label}»`);
    }
    return element;
  }

  async function click(label: string): Promise<void> {
    button(label).click();
    await harness.fixture.whenStable();
  }

  function content(): string {
    return harness.routeNativeElement!.textContent ?? '';
  }

  it('no registra la ruta en el panel por defecto', async () => {
    await setup(false);
    await harness.navigateByUrl(kitchenUrl, Login);

    expect(TestBed.inject(Router).url).toBe('/login?returnUrl=%2Fdashboard');
    expect(restoreSession).toHaveBeenCalled();
  });

  it('el acceso a la demo no abre una sesión para el área administrativa', async () => {
    await setup(true);
    await harness.navigateByUrl(kitchenUrl, OperationsBoard);
    expect(restoreSession).not.toHaveBeenCalled();

    await harness.navigateByUrl('/dashboard', Login);
    expect(TestBed.inject(Router).url).toBe('/login?returnUrl=%2Fdashboard');
    expect(restoreSession).toHaveBeenCalled();
    expect(content()).not.toContain('Entrar con Keycloak local');
  });

  it('comparte las fases de cocina y las ofertas de despacho en una misma visita', async () => {
    await setup(true);
    await harness.navigateByUrl(dispatchUrl, OperationsBoard);
    expect(content()).toContain('No hay pedidos para despachar');

    await harness.navigateByUrl(kitchenUrl, OperationsBoard);
    expect(content()).toContain('Bol de prueba');
    expect(content()).toContain('Pendiente de aceptar');
    expect(content()).toContain('Versión 0');
    await click('Aceptar pedido');
    expect(content()).toContain('En cocina');
    expect(content()).toContain('Versión 1');
    await click('Marcar como listo');
    expect(content()).toContain('No hay pedidos pendientes de aceptar');
    expect(content()).toContain('Listo para recoger');

    await harness.navigateByUrl(dispatchUrl, OperationsBoard);
    expect(content()).toContain('Listo para recoger');
    expect(content()).toContain('Versión 2');
    expect(content()).toContain('Aún no has creado ofertas');

    const createOffer = spyOn(TestBed.inject(OperationsMock), 'createOffer').and.callThrough();
    await click('Ofrecer a repartidor #105');
    expect(createOffer).toHaveBeenCalledWith(
      '201',
      { riderId: '105', expectedVersion: 2, requestId: jasmine.any(String) },
    );
    expect(content()).toContain('Repartidor #105 · Pendiente');
    expect(content()).toContain('Ofertas pendientes de respuesta');

    await click('Ofrecer a repartidor #106');
    expect(content()).toContain('Repartidor #106 · Pendiente');
    expect(content()).toContain('No hay más repartidores disponibles');
    expect(content()).toContain('Versión 2');
  });

  it('bloquea un comando obsoleto y exige revisar el pedido actualizado antes de reintentar', async () => {
    await setup(true);
    await harness.navigateByUrl(kitchenUrl, OperationsBoard);
    const act = spyOn(TestBed.inject(OperationsMock), 'actInKitchen').and.callThrough();

    await click('Simular cambio concurrente');
    await click('Aceptar pedido');
    expect(act.calls.mostRecent().args[1].expectedVersion).toBe(0);
    expect(content()).toContain('La acción no se aplicó');
    expect(content()).not.toContain('Pedido aceptado en la demo');
    expect(button('Aceptar pedido').disabled).toBeTrue();

    await click('Recargar cola');
    expect(content()).toContain('Pendiente de aceptar');
    expect(content()).toContain('Versión 1');
    expect(button('Aceptar pedido').disabled).toBeFalse();
    await click('Aceptar pedido');
    expect(act.calls.mostRecent().args[1].expectedVersion).toBe(1);
    expect(act.calls.mostRecent().args[1].requestId).not.toBe(act.calls.first().args[1].requestId);
    expect(content()).toContain('Pedido aceptado en la demo');
    expect(content()).toContain('Versión 2');
  });

  it('no crea una oferta con una versión obsoleta en despacho', async () => {
    await setup(true);
    await harness.navigateByUrl(kitchenUrl, OperationsBoard);
    await click('Aceptar pedido');
    await harness.navigateByUrl(dispatchUrl, OperationsBoard);
    expect(content()).toContain('En cocina');

    await click('Simular cambio concurrente');
    await click('Ofrecer a repartidor #105');
    expect(content()).toContain('La acción no se aplicó');
    expect(content()).toContain('Aún no has creado ofertas');
    expect(button('Ofrecer a repartidor #106').disabled).toBeTrue();

    await click('Recargar cola');
    expect(content()).toContain('Versión 2');
    await click('Ofrecer a repartidor #105');
    expect(content()).toContain('Repartidor #105 · Pendiente');
  });
});
