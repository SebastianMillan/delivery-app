import { CurrencyPipe, DatePipe } from '@angular/common';
import {
  afterNextRender,
  ChangeDetectionStrategy,
  Component,
  computed,
  DOCUMENT,
  ElementRef,
  inject,
  Injector,
  signal,
  viewChild,
} from '@angular/core';
import { RouterLink } from '@angular/router';
import { IonContent } from '@ionic/angular/ion-content';
import { firstValueFrom, Observable, timeout } from 'rxjs';
import { CustomerSession } from '../../core/auth/customer-session';
import { Cart, CustomerCart } from '../cart/customer-cart';
import { CheckoutTotals } from '../checkout/checkout-totals';
import {
  AddressCandidate,
  AddressFixture,
  Checkout,
  checkoutProblem,
  CheckoutStart,
  CheckoutV1Api,
  Quote,
  VerifiedAddress,
} from './checkout-v1.api';

type KnownAttempt = { checkoutId: string; cartRevision?: string };
type SavedAttempt = KnownAttempt | CheckoutStart;
type LateCheckout = Extract<Checkout, { status: 'CLOSED_UNFULFILLED' }>;
const uuid = /^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/i;
const CHANGE_CART = 'Cambia la cesta antes de preparar otra compra.';

const REQUOTE = new Set([
  'cart.changed',
  'quote.changed',
  'quote.expired',
  'quote.not-found',
  'quote.revision-mismatch',
  'checkout.address-not-found',
  'checkout.revision-in-use',
  'checkout.stripe-unsupported-total',
  'order.product-unavailable',
  'coverage.outside-zone',
  'coverage.below-minimum',
  'coverage.closed',
  'coverage.paused',
]);

@Component({
  imports: [CheckoutTotals, CurrencyPipe, DatePipe, IonContent, RouterLink],
  providers: [CheckoutV1Api],
  templateUrl: './checkout-v1.page.html',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class CheckoutV1Page {
  private readonly api = inject(CheckoutV1Api);
  private readonly carts = inject(CustomerCart);
  private readonly session = inject(CustomerSession);
  private readonly document = inject(DOCUMENT);
  private readonly injector = inject(Injector);
  private readonly heading = viewChild.required<ElementRef<HTMLHeadingElement>>('heading');
  private readonly stepHeading = viewChild<ElementRef<HTMLHeadingElement>>('stepHeading');
  private readonly accountRevision = signal<number | null>(null);
  private storageKey = '';
  private lastQuote: Quote | null = null;

  protected readonly activeAccount = computed(
    () => !!this.session.profile() && this.accountRevision() === this.session.access.revision,
  );
  protected readonly cart = signal<Cart | null>(null);
  protected readonly destination = signal<AddressFixture>('INSIDE');
  protected readonly fixtures: { value: AddressFixture; label: string }[] = [
    { value: 'INSIDE', label: 'Dentro de la zona' },
    { value: 'EDGE', label: 'En el límite de la zona' },
    { value: 'OUTSIDE', label: 'Fuera de la zona' },
    { value: 'AMBIGUOUS', label: 'Dirección ambigua' },
    { value: 'NO_ROUTE', label: 'Sin ruta estimable' },
    { value: 'PROVIDER_UNAVAILABLE', label: 'Verificador no disponible' },
  ];
  protected readonly candidates = signal<AddressCandidate[]>([]);
  protected readonly address = signal<VerifiedAddress | null>(null);
  protected readonly quote = signal<Quote | null>(null);
  protected readonly previousTotal = signal<Quote['totals'] | null>(null);
  protected readonly savedAttempt = signal<SavedAttempt | null>(null);
  protected readonly checkout = signal<Checkout | null>(null);
  protected readonly lateCharges = signal<KnownAttempt[]>([]);
  protected readonly checkedRefund = signal<LateCheckout | null>(null);
  protected readonly refundLabels: Record<LateCheckout['refundStatus'], string> = {
    REFUND_PENDING: 'Reembolso pendiente.',
    REFUNDED: 'Reembolso confirmado.',
    REFUND_FAILED: 'El reembolso falló. Contacta con soporte.',
  };
  protected readonly busy = signal(false);
  protected readonly error = signal('');
  protected readonly canStartAgain = computed(() => {
    const status = this.checkout()?.status;
    return (
      status === 'EXPIRED' ||
      status === 'FAILED' ||
      status === 'COMPLETED' ||
      status === 'CLOSED_UNFULFILLED'
    );
  });

  ionViewWillEnter() {
    if (this.accountRevision() !== this.session.access.revision) {
      this.storageKey = '';
      this.lastQuote = null;
      this.cart.set(null);
      this.destination.set('INSIDE');
      this.candidates.set([]);
      this.address.set(null);
      this.quote.set(null);
      this.previousTotal.set(null);
      this.savedAttempt.set(null);
      this.checkout.set(null);
      this.lateCharges.set([]);
      this.checkedRefund.set(null);
      this.busy.set(false);
      this.accountRevision.set(this.session.access.revision);
    }
    void this.open();
  }

  ionViewDidEnter() {
    this.heading().nativeElement.focus();
  }

  protected open() {
    return this.run(async (revision) => {
      const { userId } = await this.read(this.api.me(), revision);
      this.storageKey = `luxury-delivery.checkout-v1:${this.api.url}:${userId}`;
      const saved = this.readSavedAttempt();
      this.savedAttempt.set(saved);
      this.quote.set(null);
      this.checkout.set(null);
      if (saved && 'checkoutId' in saved) {
        await this.getCheckout(saved.checkoutId, revision);
      } else if (!saved) {
        this.cart.set(await this.readCart(revision));
      }
    }, 'No se pudo cargar la compra o consultar el intento guardado. Vuelve a intentarlo.');
  }

  protected selectDestination(index: number) {
    const option = this.fixtures[index];
    if (option) this.changeDestination(option.value);
  }

  private changeDestination(fixture: AddressFixture) {
    this.destination.set(fixture);
    this.candidates.set([]);
    this.address.set(null);
    this.quote.set(null);
    this.error.set('');
  }

  protected review(fixture = this.destination()) {
    if (this.savedAttempt()) return;
    return this.run(async (revision) => {
      this.changeDestination(fixture);
      const cart = await this.readCart(revision);
      this.cart.set(cart);
      if (!cart.revision || !cart.items.length || cart.items.some((item) => !item.available))
        return;
      if (this.hasLateCharge(cart.revision)) {
        this.error.set(CHANGE_CART);
        return;
      }

      const address = await this.read(this.api.verify(fixture), revision);
      this.address.set(address);
      const quote = await this.read(
        this.api.quote({ cartRevision: cart.revision, addressId: address.addressId }),
        revision,
      );
      const previous = this.lastQuote?.totals;
      this.previousTotal.set(
        previous &&
          (previous.totalMinor !== quote.totals.totalMinor ||
            previous.currency !== quote.totals.currency)
          ? previous
          : null,
      );
      this.lastQuote = quote;
      this.quote.set(quote);
      this.focusStep();
    }, 'No se pudo cotizar. Tu cesta se conserva.');
  }

  protected start() {
    const quote = this.quote();
    if (!quote || this.savedAttempt()) return;
    return this.run(async (revision) => {
      const saved = this.readSavedAttempt();
      if (saved) {
        this.savedAttempt.set(saved);
        if ('checkoutId' in saved) await this.getCheckout(saved.checkoutId, revision);
        return;
      }
      if (this.hasLateCharge(quote.cartRevision)) {
        this.quote.set(null);
        this.error.set(CHANGE_CART);
        return;
      }
      const pending = {
        key: crypto.randomUUID(),
        request: { quoteId: quote.quoteId, cartRevision: quote.cartRevision },
      };
      this.save(pending);
      await this.send(pending, revision);
      this.focusStep();
    }, 'No se pudo comprobar el inicio. Recupera el intento antes de volver a cotizar.');
  }

  protected consult() {
    return this.run(async (revision) => {
      const saved = this.readSavedAttempt();
      this.savedAttempt.set(saved);
      if (!saved) {
        this.checkout.set(null);
        this.quote.set(null);
        this.cart.set(await this.readCart(revision));
        return;
      }
      if ('checkoutId' in saved) {
        if (saved.checkoutId !== this.checkout()?.checkoutId) this.checkout.set(null);
        await this.getCheckout(saved.checkoutId, revision);
      } else {
        await this.send(saved, revision);
        this.focusStep();
      }
    }, 'No se pudo consultar el intento. Vuelve a intentarlo.');
  }

  protected startAgain() {
    const checkout = this.checkout();
    if (!checkout || !this.canStartAgain()) return;
    return this.run(async (revision) => {
      const cart = await this.readCart(revision);
      const saved = this.readSavedAttempt();
      if (!saved || !('checkoutId' in saved) || saved.checkoutId !== checkout.checkoutId) {
        this.checkout.set(null);
        this.savedAttempt.set(saved);
        if (saved && 'checkoutId' in saved) await this.getCheckout(saved.checkoutId, revision);
        if (!saved) this.cart.set(cart);
        return;
      }
      const lateCharge = checkout.status === 'CLOSED_UNFULFILLED' ? saved : undefined;
      if (
        lateCharge &&
        (!cart.revision ||
          cart.revision === lateCharge.cartRevision ||
          this.hasLateCharge(cart.revision))
      ) {
        this.error.set(CHANGE_CART);
        return;
      }
      this.save(null, lateCharge);
      this.checkout.set(null);
      this.quote.set(null);
      this.address.set(null);
      this.lastQuote = null;
      this.cart.set(cart);
      this.focusStep();
    }, 'No se pudo preparar otra compra. Vuelve a intentarlo.');
  }

  protected consultRefund(checkoutId: string) {
    return this.run(async (revision) => {
      this.checkedRefund.set(null);
      const checkout = await this.read(this.api.checkout(checkoutId), revision);
      if (checkout.status !== 'CLOSED_UNFULFILLED') throw new Error('Cargo tardío no disponible.');
      this.checkedRefund.set(checkout);
    }, 'No se pudo consultar el reembolso. Vuelve a intentarlo.');
  }

  private async send(pending: CheckoutStart, revision: number) {
    const result = await this.read(this.api.start(pending), revision).then(
      (checkout) => ({ checkout }),
      (error: unknown) => ({ error }),
    );
    if (revision !== this.session.access.revision) return;

    const { attempt: saved, lateCharges } = this.readJournal();
    const { cartRevision, quoteId } = pending.request;
    if (
      !saved ||
      !('key' in saved) ||
      saved.key !== pending.key ||
      saved.request.cartRevision !== cartRevision ||
      saved.request.quoteId !== quoteId
    ) {
      this.lateCharges.set(lateCharges);
      this.savedAttempt.set(saved);
      this.checkout.set(null);
      this.quote.set(null);
      if (!saved) {
        this.cart.set(await this.readCart(revision));
      } else if ('checkoutId' in saved) {
        await this.getCheckout(saved.checkoutId, revision);
      }
      return;
    }

    if ('error' in result) {
      const { code } = checkoutProblem(result.error);
      if (code && REQUOTE.has(code)) {
        this.writeJournal(null, lateCharges);
        this.quote.set(null);
      }
      throw result.error;
    }
    const { checkoutId } = result.checkout;
    this.writeJournal({ checkoutId, cartRevision }, lateCharges);
    await this.getCheckout(checkoutId, revision);
  }

  private async getCheckout(checkoutId: string, revision: number) {
    this.checkout.set(await this.read(this.api.checkout(checkoutId), revision));
  }

  private readCart(revision: number) {
    return this.read(this.carts.get().pipe(timeout(10000)), revision);
  }

  private async read<T>(request: Observable<T>, revision: number): Promise<T> {
    const value = await firstValueFrom(request);
    if (revision !== this.session.access.revision) throw new Error('La sesión ha cambiado.');
    return value;
  }

  private readSavedAttempt(): SavedAttempt | null {
    const { attempt, lateCharges } = this.readJournal();
    this.lateCharges.set(lateCharges);
    return attempt;
  }

  private hasLateCharge(cartRevision: string) {
    return this.readJournal().lateCharges.some((attempt) => attempt.cartRevision === cartRevision);
  }

  private readJournal(): { attempt: SavedAttempt | null; lateCharges: KnownAttempt[] } {
    const stored = this.storage().getItem(this.storageKey);
    if (stored === null) return { attempt: null, lateCharges: [] };
    const entry = JSON.parse(stored) as
      | (Partial<CheckoutStart & KnownAttempt> & {
          lateCharges?: KnownAttempt[];
        })
      | null;
    const lateCharges = entry?.lateCharges ?? [];
    if (!Array.isArray(lateCharges) || !lateCharges.every(isKnownAttempt)) {
      throw new Error('Los cargos guardados no son válidos.');
    }
    if (isKnownAttempt(entry)) {
      const { checkoutId, cartRevision } = entry;
      return { attempt: { checkoutId, cartRevision }, lateCharges };
    }
    if (
      isUuid(entry?.key) &&
      isUuid(entry.request?.quoteId) &&
      isUuid(entry.request.cartRevision)
    ) {
      return { attempt: { key: entry.key, request: entry.request }, lateCharges };
    }
    if (lateCharges.length && !entry?.checkoutId && !entry?.key && !entry?.request) {
      return { attempt: null, lateCharges };
    }
    throw new Error('El intento guardado no es válido.');
  }

  private save(attempt: SavedAttempt | null, lateCharge?: KnownAttempt) {
    const { lateCharges } = this.readJournal();
    if (lateCharge && !lateCharges.some(({ checkoutId }) => checkoutId === lateCharge.checkoutId)) {
      lateCharges.push(lateCharge);
    }
    this.writeJournal(attempt, lateCharges);
  }

  private writeJournal(attempt: SavedAttempt | null, lateCharges: KnownAttempt[]) {
    const storage = this.storage();
    if (lateCharges.length) {
      storage.setItem(this.storageKey, JSON.stringify({ ...attempt, lateCharges }));
    } else if (attempt) {
      storage.setItem(this.storageKey, JSON.stringify(attempt));
    } else {
      storage.removeItem(this.storageKey);
    }
    this.savedAttempt.set(attempt);
    this.lateCharges.set(lateCharges);
  }

  private storage(): Storage {
    const storage = this.document.defaultView?.localStorage;
    if (!storage || !this.storageKey) throw new Error('Recuperación local no disponible.');
    return storage;
  }

  private focusStep() {
    afterNextRender(() => (this.stepHeading() ?? this.heading()).nativeElement.focus(), {
      injector: this.injector,
    });
  }

  private async run(action: (revision: number) => Promise<void>, fallback: string) {
    if (this.busy() || !this.activeAccount()) return;
    const revision = this.session.access.revision;
    this.busy.set(true);
    this.error.set('');
    try {
      await action(revision);
    } catch (error) {
      if (revision === this.session.access.revision) {
        const { code, detail, candidates } = checkoutProblem(error);
        if (code === 'geo.address-ambiguous') this.candidates.set(candidates ?? []);
        this.error.set(
          code === 'checkout.revision-in-use'
            ? 'Ya existe un intento para esta revisión. Consulta el intento existente o cambia la cesta.'
            : code && typeof detail === 'string'
              ? detail
              : fallback,
        );
      }
    } finally {
      if (revision === this.session.access.revision) this.busy.set(false);
    }
  }
}

function isUuid(value: unknown): value is string {
  return typeof value === 'string' && uuid.test(value);
}

function isKnownAttempt(value: unknown): value is KnownAttempt {
  const attempt = value as Partial<KnownAttempt> | null;
  return (
    isUuid(attempt?.checkoutId) &&
    (attempt.cartRevision === undefined || isUuid(attempt.cartRevision))
  );
}
