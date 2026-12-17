import { registerLocaleData } from '@angular/common';
import localeEs from '@angular/common/locales/es';
import { LOCALE_ID } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { provideIonicAngular } from '@ionic/angular/provide';
import { ATTEMPT_STORAGE_KEY, CheckoutPreviewMock } from './checkout-preview.mock';
import { CheckoutPreviewPage } from './checkout-preview.page';

registerLocaleData(localeEs);

describe('CheckoutPreviewPage', () => {
  let fixture: ComponentFixture<CheckoutPreviewPage>;
  let page: HTMLElement;

  beforeEach(async () => {
    sessionStorage.removeItem(ATTEMPT_STORAGE_KEY);
    TestBed.configureTestingModule({
      providers: [
        provideRouter([]),
        provideIonicAngular({ animated: false }),
        { provide: LOCALE_ID, useValue: 'es-ES' },
      ],
    });
    await openPage();
  });

  afterEach(() => sessionStorage.removeItem(ATTEMPT_STORAGE_KEY));

  async function openPage() {
    fixture = TestBed.createComponent(CheckoutPreviewPage);
    page = fixture.nativeElement;
    await fixture.whenStable();
  }

  function button(label: string): HTMLButtonElement {
    const match = [...page.querySelectorAll('button')].find((item) =>
      item.textContent?.includes(label),
    );
    if (!match) throw new Error(`No se encontró el botón: ${label}`);
    return match;
  }

  async function changeCondition(value: string) {
    const select = page.querySelector<HTMLSelectElement>('#checkout-condition')!;
    select.value = value;
    select.dispatchEvent(new Event('change'));
    await fixture.whenStable();
  }

  it('muestra el desglose y exige aceptar el total nuevo aunque se pulse dos veces', async () => {
    expect(page.textContent).toMatch(/24,30\s?€/);
    expect(page.textContent).toContain('Impuestos incluidos');
    expect(page.textContent).toContain('13:40');

    await changeCondition('higher-fee');
    const pay = button('Continuar al pago');
    pay.click();
    pay.click();
    await fixture.whenStable();

    expect(page.textContent).toMatch(/Antes 24,30\s?€;\s+ahora 25,80\s?€/);
    expect(pay.disabled).toBe(true);
    expect(sessionStorage.getItem(ATTEMPT_STORAGE_KEY)).toBeNull();

    const accept = page.querySelector<HTMLInputElement>('section input[type="checkbox"]')!;
    accept.click();
    await fixture.whenStable();
    pay.click();
    await fixture.whenStable();
    expect(page.textContent).toContain('Pago pendiente de verificación');
  });

  it('bloquea el pago fuera de cobertura, conserva la cesta y vuelve a cotizar', async () => {
    await changeCondition('outside');
    button('Continuar al pago').click();
    await fixture.whenStable();

    expect(page.textContent).toContain('Dirección fuera de cobertura');
    expect(page.textContent).toContain('2 × Bol de prueba');
    expect(page.textContent).not.toContain('Continuar al pago');
    expect(sessionStorage.getItem(ATTEMPT_STORAGE_KEY)).toBeNull();
    await changeCondition('normal');
    button('Volver a consultar cobertura').click();
    await fixture.whenStable();
    expect(button('Continuar al pago').textContent).toMatch(/24,30\s?€/);
  });

  it('recupera un único intento pendiente y solo confirma mediante consulta', async () => {
    const pay = button('Continuar al pago');
    pay.click();
    pay.click();
    await fixture.whenStable();

    const api = fixture.debugElement.injector.get(CheckoutPreviewMock);
    const attemptId = api.recoverCheckoutId()!;
    const quote = api.quote();
    if (!('quoteId' in quote)) throw new Error('Falta la cotización');
    expect(
      api.createCheckout(
        { quoteId: quote.quoteId, cartRevision: quote.cartRevision },
        { 'Idempotency-Key': crypto.randomUUID() },
        false,
      )?.checkoutId,
    ).toBe(attemptId);
    fixture.destroy();
    await openPage();
    expect(page.textContent).toContain('Pago pendiente de verificación');
    expect(page.textContent).toContain(attemptId);

    button('Simular confirmación').click();
    await fixture.whenStable();
    expect(page.textContent).toContain('Pago pendiente de verificación');
    button('Consultar estado').click();
    await fixture.whenStable();
    expect(page.textContent).toContain('Pedido #201 confirmado');
    expect(page.textContent).toContain(attemptId);
    expect(page.textContent).not.toContain('Continuar al pago');
  });

  it('recupera un cargo tardío con reembolso pendiente y sin pedido', async () => {
    page.querySelector<HTMLInputElement>('details input[type="checkbox"]')!.click();
    button('Continuar al pago').click();
    await fixture.whenStable();
    button('Simular confirmación').click();

    fixture.destroy();
    await openPage();
    expect(page.textContent).toContain('Pago recibido fuera de plazo');
    expect(page.textContent).toContain('Reembolso pendiente');
    expect(page.textContent).toContain('No se creó ningún pedido');
    expect(page.textContent).not.toContain('Continuar al pago');
  });
});
