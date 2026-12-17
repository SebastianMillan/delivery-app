import { CurrencyPipe } from '@angular/common';
import {
  afterNextRender,
  ChangeDetectionStrategy,
  Component,
  ElementRef,
  inject,
  Injector,
  signal,
  viewChild,
} from '@angular/core';
import { RouterLink } from '@angular/router';
import { IonContent } from '@ionic/angular/ion-content';
import { CheckoutTotals } from '../checkout/checkout-totals';
import { CheckoutPreviewMock, previewAddress, previewItems } from './checkout-preview.mock';
import type { Checkout, Quote } from './checkout-preview.mock';

const serviceTime = new Intl.DateTimeFormat('es-ES', {
  hour: '2-digit',
  minute: '2-digit',
  timeZone: 'Europe/Madrid',
});

@Component({
  imports: [CheckoutTotals, CurrencyPipe, IonContent, RouterLink],
  providers: [CheckoutPreviewMock],
  templateUrl: './checkout-preview.page.html',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class CheckoutPreviewPage {
  private readonly mock = inject(CheckoutPreviewMock);
  private readonly injector = inject(Injector);
  private readonly heading = viewChild.required<ElementRef<HTMLHeadingElement>>('heading');
  private readonly reviewHeading = viewChild<ElementRef<HTMLHeadingElement>>('reviewHeading');
  private readonly paymentHeading = viewChild<ElementRef<HTMLHeadingElement>>('paymentHeading');
  private lastCoveredQuote?: Quote;

  protected readonly address = previewAddress;
  protected readonly items = previewItems;
  protected readonly quote = signal<Quote | null>(null);
  protected readonly previousTotal = signal<Quote['totals'] | null>(null);
  protected readonly acceptsNewTotal = signal(false);
  protected readonly checkout = signal<Checkout | null>(null);
  protected readonly coverageMessage = signal('');
  protected readonly storageError = signal('');
  protected readonly captureSimulated = signal(false);
  protected readonly latePayment = signal(false);

  constructor() {
    this.consult();
  }

  ionViewDidEnter() {
    this.heading().nativeElement.focus();
  }

  protected time(timestamp: string): string {
    return serviceTime.format(new Date(timestamp));
  }

  protected changeCondition(value: string) {
    if (value === 'normal' || value === 'higher-fee' || value === 'outside') {
      this.mock.condition = value;
    }
  }

  protected reviewQuote() {
    const wasBlocked = !!this.coverageMessage();
    const result = this.mock.quote();
    this.coverageMessage.set('quoteId' in result ? '' : result.title);
    if (!('quoteId' in result)) {
      this.quote.set(null);
      this.previousTotal.set(null);
      if (!wasBlocked) this.focusReview();
      return;
    }

    const previous = this.lastCoveredQuote;
    if (previous && previous.quoteId !== result.quoteId) {
      this.previousTotal.set(previous.totals);
      this.acceptsNewTotal.set(false);
      this.focusReview();
    } else if (wasBlocked) {
      this.focusReview();
    }
    this.quote.set(result);
    this.lastCoveredQuote = result;
  }

  protected continueToPayment() {
    const quote = this.quote();
    if (!quote || this.checkout() || this.storageError()) return;
    if (this.previousTotal() && !this.acceptsNewTotal()) return;

    try {
      const attempt = this.mock.createCheckout(
        { quoteId: quote.quoteId, cartRevision: quote.cartRevision },
        { 'Idempotency-Key': crypto.randomUUID() },
        this.latePayment(),
      );
      if (!attempt) {
        this.reviewQuote();
        return;
      }

      this.checkout.set(attempt);
      afterNextRender(
        { write: () => this.paymentHeading()?.nativeElement.focus() },
        { injector: this.injector },
      );
    } catch {
      this.storageError.set(
        'No se pudo guardar el intento. Consulta su estado antes de continuar.',
      );
    }
  }

  protected consult() {
    try {
      const checkoutId = this.mock.recoverCheckoutId();
      this.checkout.set(checkoutId ? this.mock.getCheckout(checkoutId) : null);
      this.storageError.set('');
      if (!checkoutId) this.reviewQuote();
    } catch {
      this.storageError.set('No se pudo recuperar el intento. Vuelve a consultar su estado.');
    }
  }

  protected simulateCapture(checkoutId: string) {
    try {
      this.mock.simulateCapture(checkoutId);
      this.captureSimulated.set(true);
    } catch {
      this.storageError.set('No se pudo simular el cobro. Vuelve a consultar el estado.');
    }
  }

  private focusReview() {
    afterNextRender(
      { write: () => this.reviewHeading()?.nativeElement.focus() },
      { injector: this.injector },
    );
  }
}
