import { DOCUMENT, inject, Injectable } from '@angular/core';
import type { components, operations } from '../../../../../contracts/generated/api-v1';
import exchanges from '../../../../../contracts/fixtures/http.json';

type Schemas = components['schemas'];
export type Quote = Schemas['Quote'];
export type Checkout = Schemas['Checkout'];

type CheckoutHeaders = operations['createCheckout']['parameters']['header'];
type CheckoutRequest = Schemas['CheckoutRequest'];
type Pending = Extract<Checkout, { status: 'PENDING_PAYMENT' }>;
type Completed = Extract<Checkout, { status: 'COMPLETED' }>;
type Late = Extract<Checkout, { status: 'CLOSED_UNFULFILLED' }>;

function fixtureBody<T>(name: string): T {
  const exchange = exchanges.find((entry) => entry.name === name);
  if (!exchange?.response.body) throw new Error(`Falta la fixture BASE-03: ${name}`);
  return exchange.response.body as T;
}

const originalQuote = fixtureBody<Quote>('quote');
const outsideCoverage = fixtureBody<Schemas['Problem']>('quote-outside-coverage');
export const previewItems = fixtureBody<Schemas['ClientOrder']>('client-delivered').lines;
export const previewAddress = fixtureBody<Schemas['Assignment']>('rider-pickup').deliveryAddress!;

const increasedQuote: Quote = {
  ...originalQuote,
  quoteId: '00000000-0000-4000-8000-000000000030',
  totals: {
    ...originalQuote.totals,
    deliveryFeeMinor: originalQuote.totals.deliveryFeeMinor + 150,
    taxIncludedMinor: originalQuote.totals.taxIncludedMinor + 14,
    totalMinor: originalQuote.totals.totalMinor + 150,
  },
};

const pending = fixtureBody<Pending>('checkout-start');
const completed = fixtureBody<Completed>('checkout-paid');
const late = fixtureBody<Late>('checkout-late-charge');

export const ATTEMPT_STORAGE_KEY = 'luxury-delivery.checkout-preview.attempt';
type Attempt = {
  checkoutId: Checkout['checkoutId'];
  quoteId: Quote['quoteId'];
  idempotencyKey: CheckoutHeaders['Idempotency-Key'];
  captured: boolean;
};

@Injectable()
export class CheckoutPreviewMock {
  private readonly document = inject(DOCUMENT);
  condition: 'normal' | 'higher-fee' | 'outside' = 'normal';

  quote(): Quote | Schemas['Problem'] {
    if (this.condition === 'outside') return outsideCoverage;
    return this.condition === 'higher-fee' ? increasedQuote : originalQuote;
  }

  createCheckout(
    request: CheckoutRequest,
    headers: CheckoutHeaders,
    latePayment: boolean,
  ): Checkout | null {
    const attempt = this.readAttempt();
    const idempotencyKey = headers['Idempotency-Key'];
    if (request.cartRevision !== originalQuote.cartRevision || !idempotencyKey) {
      throw new Error('Solicitud de checkout fuera de la fixture');
    }

    // shortcut: una cesta sintética por pestaña; la API real deduplicará por revisión y propietario.
    if (attempt) {
      if (attempt.idempotencyKey === idempotencyKey && attempt.quoteId !== request.quoteId) {
        throw new Error('La clave ya corresponde a otra cotización');
      }
      return this.checkoutFor(attempt);
    }

    const currentQuote = this.quote();
    if (!('quoteId' in currentQuote) || currentQuote.quoteId !== request.quoteId) return null;

    const created: Attempt = {
      checkoutId: latePayment ? late.checkoutId : pending.checkoutId,
      quoteId: request.quoteId,
      idempotencyKey,
      captured: false,
    };
    this.storeAttempt(created);
    return this.checkoutFor(created);
  }

  recoverCheckoutId(): string | null {
    return this.readAttempt()?.checkoutId ?? null;
  }

  getCheckout(checkoutId: string): Checkout {
    const attempt = this.readAttempt();
    if (!attempt || attempt.checkoutId !== checkoutId) throw new Error('Intento no encontrado');
    return this.checkoutFor(attempt);
  }

  simulateCapture(checkoutId: string) {
    const attempt = this.readAttempt();
    if (!attempt || attempt.checkoutId !== checkoutId) throw new Error('Intento no encontrado');
    this.storeAttempt({ ...attempt, captured: true });
  }

  private checkoutFor(attempt: Attempt): Checkout {
    if (attempt.captured) return attempt.checkoutId === late.checkoutId ? late : completed;
    return { ...pending, checkoutId: attempt.checkoutId };
  }

  private get storage(): Storage {
    const storage = this.document.defaultView?.sessionStorage;
    if (!storage) throw new Error('Almacenamiento de la demo no disponible');
    return storage;
  }

  private storeAttempt(attempt: Attempt) {
    this.storage.setItem(ATTEMPT_STORAGE_KEY, JSON.stringify(attempt));
  }

  private readAttempt(): Attempt | null {
    const saved = this.storage.getItem(ATTEMPT_STORAGE_KEY);
    if (saved === null) return null;

    const { checkoutId, quoteId, idempotencyKey, captured }: Partial<Attempt> =
      JSON.parse(saved) ?? {};
    if (
      (checkoutId !== pending.checkoutId && checkoutId !== late.checkoutId) ||
      (quoteId !== originalQuote.quoteId && quoteId !== increasedQuote.quoteId) ||
      typeof idempotencyKey !== 'string' ||
      typeof captured !== 'boolean'
    ) {
      throw new Error('Intento de la demo no válido');
    }
    return { checkoutId, quoteId, idempotencyKey, captured };
  }
}
