import { TestBed } from '@angular/core/testing';
import { provideRouter, Router } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { routes as demoRoutes } from '../../app.routes.demo';
import { routes } from '../../app.routes';
import { DemoRiderSession } from '../../core/auth/demo-rider-session';

describe('Ruta demo de ofertas y encargo', () => {
  it('no está disponible en la configuración normal', async () => {
    TestBed.configureTestingModule({ providers: [provideRouter(routes)] });
    const harness = await RouterTestingHarness.create('/turno/encargo');
    expect(TestBed.inject(Router).url).toBe('/');
    expect(harness.routeNativeElement?.textContent).toContain('Acceso aún no disponible');
  });

  it('requiere un turno activo en la demo', async () => {
    TestBed.configureTestingModule({ providers: [provideRouter(demoRoutes)] });
    await RouterTestingHarness.create('/turno/encargo');
    expect(TestBed.inject(Router).url).toBe('/invitacion');
  });

  it('navega desde el turno, recupera el encargo y verifica la entrega tras perder la respuesta', async () => {
    TestBed.configureTestingModule({ providers: [provideRouter(demoRoutes)] });
    const session = TestBed.inject(DemoRiderSession);
    session.activate('DEMO-ALBA');
    session.setAvailable(true);
    const harness = await RouterTestingHarness.create('/turno');
    const view = () => harness.routeNativeElement!;
    const click = async (label: string) => {
      const button = [...view().querySelectorAll('button')].find(
        (element) => element.textContent.trim() === label,
      );
      if (!button) throw new Error(`Missing button: ${label}`);
      button.click();
      await harness.fixture.whenStable();
    };

    view().querySelector<HTMLAnchorElement>('a[href="/turno/encargo"]')!.click();
    await harness.fixture.whenStable();
    expect(TestBed.inject(Router).url).toBe('/turno/encargo');
    expect(view().textContent).toContain('Oferta del pedido 201');
    expect(view().textContent).not.toContain('Destino:');
    await click('Aceptar oferta');
    expect(view().textContent).toContain('En preparación');
    expect(view().textContent).not.toContain('Confirmar recogida');

    await harness.navigateByUrl('/turno');
    await harness.navigateByUrl('/turno/encargo');
    await harness.fixture.whenStable();
    expect(view().textContent).toContain('En preparación');
    view().querySelector('details')!.open = true;
    await click('Simular que el pedido está listo');
    await click('Confirmar recogida');
    expect(view().textContent).toContain('Destino:');

    const submitPin = async (value: string) => {
      const form = view().querySelector('form')!;
      const input = form.querySelector('input')!;
      input.value = value;
      input.dispatchEvent(new Event('input'));
      form.requestSubmit();
      await harness.fixture.whenStable();
    };
    await submitPin('000002');
    expect(view().textContent).toContain('El PIN no coincide');
    expect(view().querySelector('#delivery-pin')?.getAttribute('aria-invalid')).toBe('true');

    view().querySelector<HTMLInputElement>('details input[type=checkbox]')!.click();
    await submitPin('042830');
    expect(view().textContent).toContain('Acción pendiente');
    expect(view().textContent).not.toContain('Entrega confirmada');
    expect(view().querySelector('input[type=text]')?.getAttribute('readonly')).not.toBeNull();
    await click('Consultar estado y reintentar');
    expect(view().textContent).toContain('Entrega confirmada');
    expect(view().textContent).not.toContain('Destino:');
  });
});
