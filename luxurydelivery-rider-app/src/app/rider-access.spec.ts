import { TestBed } from '@angular/core/testing';
import { provideRouter, Router } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { routes as demoRoutes } from './app.routes.demo';
import { routes } from './app.routes';
import { DemoRiderSession } from './core/auth/demo-rider-session';

describe('App de reparto', () => {
  it('mantiene el acceso cerrado en el build normal, también por URL directa', async () => {
    TestBed.configureTestingModule({ providers: [provideRouter(routes)] });
    const harness = await RouterTestingHarness.create('/turno?code=DEMO-ALBA');
    expect(TestBed.inject(Router).url).toBe('/');
    expect(harness.routeNativeElement?.textContent).toContain('Acceso aún no disponible');

    await harness.navigateByUrl('/invitacion');
    expect(harness.routeNativeElement?.querySelector('form')).toBeNull();
  });
});

describe('Acceso por invitación demo', () => {
  let harness: RouterTestingHarness;
  let router: Router;

  beforeEach(async () => {
    TestBed.configureTestingModule({ providers: [provideRouter(demoRoutes)] });
    router = TestBed.inject(Router);
    harness = await RouterTestingHarness.create('/turno');
  });

  async function submitInvitation(code: string): Promise<void> {
    const form = harness.routeNativeElement!.querySelector('form')!;
    const input = form.querySelector('input')!;
    input.value = code;
    input.dispatchEvent(new Event('input'));
    form.requestSubmit();
    await harness.fixture.whenStable();
  }

  it('bloquea el turno anónimo y rechaza códigos vacíos, desconocidos o de baja', async () => {
    expect(router.url).toBe('/invitacion');
    await submitInvitation('');
    expect(harness.routeNativeElement?.textContent).toContain('Introduce un código');

    for (const code of ['RIDER-DESCONOCIDO', 'DEMO-BAJA']) {
      await submitInvitation(code);
      expect(router.url).toBe('/invitacion');
      expect(harness.routeNativeElement?.textContent).toContain(
        'no es válida o está deshabilitada',
      );
      expect(harness.routeNativeElement?.querySelector('input')?.getAttribute('aria-invalid')).toBe(
        'true',
      );
    }
    expect(harness.routeNativeElement?.textContent).not.toContain('Rider inactivo');
  });

  it('activa un perfil válido y descarta su identidad y disponibilidad al cambiar de cuenta', async () => {
    await submitInvitation(' DEMO-ALBA ');
    expect(router.url).toBe('/turno');
    expect(harness.routeNativeElement?.textContent).toContain('Alba Demo');

    const availability =
      harness.routeNativeElement!.querySelector<HTMLInputElement>('input[type="checkbox"]')!;
    expect(availability.checked).toBe(false);
    availability.click();
    await harness.fixture.whenStable();
    expect(TestBed.inject(DemoRiderSession).shift()?.available).toBe(true);

    await harness.navigateByUrl('/invitacion?code=DEMO-MATEO');
    expect(router.url).toBe('/turno');
    expect(harness.routeNativeElement?.textContent).toContain('Alba Demo');

    harness.routeNativeElement!.querySelector('button')!.click();
    await harness.fixture.whenStable();
    expect(router.url).toBe('/invitacion');
    expect(harness.routeNativeElement?.textContent).not.toContain('Alba Demo');
    expect(harness.routeNativeElement?.querySelector('input')?.value).toBe('');

    await harness.navigateByUrl('/turno');
    expect(router.url).toBe('/invitacion');
    await submitInvitation('DEMO-MATEO');
    expect(router.url).toBe('/turno');
    expect(harness.routeNativeElement?.textContent).toContain('Mateo Demo');
    expect(harness.routeNativeElement?.textContent).not.toContain('Alba Demo');
    expect(harness.routeNativeElement?.querySelector('input')?.checked).toBe(false);
  });
});
