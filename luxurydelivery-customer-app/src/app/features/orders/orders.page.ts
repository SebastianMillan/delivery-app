import { CurrencyPipe, DatePipe } from '@angular/common';
import { HttpErrorResponse } from '@angular/common/http';
import {
  ChangeDetectorRef,
  Component,
  computed,
  DOCUMENT,
  effect,
  ElementRef,
  inject,
  linkedSignal,
  signal,
  viewChild,
} from '@angular/core';
import { rxResource, toSignal } from '@angular/core/rxjs-interop';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { IonContent } from '@ionic/angular/ion-content';
import {
  catchError,
  concat,
  exhaustMap,
  firstValueFrom,
  interval,
  map,
  of,
  startWith,
  switchMap,
  takeWhile,
  timer,
} from 'rxjs';
import { CustomerSession } from '../../core/auth/customer-session';
import {
  CustomerOrders,
  isOrderInProgress,
  OrderDetails,
  ORDER_STATE_LABEL,
} from './customer-orders';
import { OrderProgress } from './order-progress';

const PAYMENT_LABEL: Record<OrderDetails['paymentStatus'], string> = {
  NOT_TRACKED: 'Sin información de pago',
  AUTHORIZED: 'Pago simulado autorizado',
  CAPTURED: 'Pago simulado confirmado',
  RELEASED: 'Autorización simulada anulada',
  REFUND_PENDING: 'Reembolso simulado pendiente',
  REFUNDED: 'Reembolso simulado completado',
};

const refreshInterval = 10_000;
type PinResult =
  { status: 'ready'; pin: string; expiresAt: number } | { status: 'expired' | 'unavailable' };
const expired: PinResult = { status: 'expired' };
const unavailable: PinResult = { status: 'unavailable' };

@Component({
  imports: [CurrencyPipe, DatePipe, IonContent, OrderProgress, RouterLink],
  templateUrl: './orders.page.html',
  host: {
    '(document:visibilitychange)': 'onVisibilityChange()',
    '(window:pagehide)': 'hidePin()',
  },
})
export class OrdersPage {
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);
  private readonly session = inject(CustomerSession);
  private readonly api = inject(CustomerOrders);
  private readonly changeDetector = inject(ChangeDetectorRef);
  private readonly document = inject(DOCUMENT);
  private readonly viewActive = signal(false);
  private readonly foreground = signal(!this.document.hidden);
  private readonly heading = viewChild.required<ElementRef<HTMLHeadingElement>>('heading');
  private readonly params = toSignal(this.route.paramMap, {
    initialValue: this.route.snapshot.paramMap,
  });

  protected readonly id = computed(() => this.params().get('id'));
  protected readonly profile = this.session.profile;
  protected readonly deliveryPinEnabled = this.route.snapshot.data['deliveryPin'] === true;
  protected readonly assignmentChatEnabled = this.route.snapshot.data['assignmentChat'] === true;
  protected readonly orderNoticesPath = this.route.snapshot.data['orderNoticesPath'] as
    | string
    | undefined;
  private readonly signedIn = computed(() => this.profile() !== null);
  private readonly accountRevision = computed(() =>
    this.profile()?.roles.includes('CLIENT') ? this.session.access.revision : null,
  );
  protected readonly isInProgress = isOrderInProgress;
  protected readonly stateLabel = ORDER_STATE_LABEL;
  protected readonly paymentLabel = PAYMENT_LABEL;
  protected readonly page = signal(0);
  protected readonly logoutBusy = signal(false);
  protected readonly logoutError = signal('');

  protected readonly list = rxResource({
    params: () => (this.session.profile() && this.id() === null ? this.page() : undefined),
    stream: ({ params }) => this.api.list(params),
  });

  protected readonly detail = rxResource({
    params: () => {
      const id = this.id();
      if (!this.signedIn() || !id || !/^[1-9]\d*$/.test(id)) return undefined;
      return { id, revision: this.deliveryPinEnabled ? this.accountRevision() : null };
    },
    stream: ({ params }) => this.api.detail(params.id),
  });

  private readonly inProgress = computed(
    () => this.detail.hasValue() && isOrderInProgress(this.detail.value().stateOrder),
  );
  private readonly onDelivery = computed(
    () => this.detail.hasValue() && this.detail.value().stateOrder === 'ON_DELIVERY',
  );
  private readonly pinScope = computed(() => {
    const id = this.id();
    const revision = this.accountRevision();
    return this.deliveryPinEnabled &&
      this.viewActive() &&
      this.foreground() &&
      revision !== null &&
      this.onDelivery() &&
      id
      ? { id, revision }
      : undefined;
  });
  protected readonly pinOpen = linkedSignal({ source: this.pinScope, computation: () => false });
  protected readonly deliveryPin = rxResource({
    params: () => (this.pinOpen() ? this.pinScope() : undefined),
    stream: ({ params }) => {
      let knownExpiry = 0;
      return interval(refreshInterval).pipe(
        startWith(0),
        exhaustMap(() =>
          this.api.deliveryPin(params.id).pipe(
            map(({ pin, expiresAt }): PinResult => {
              const expiry = Date.parse(expiresAt);
              if (typeof pin !== 'string' || !/^\d{6}$/.test(pin) || !Number.isFinite(expiry)) {
                return unavailable;
              }
              knownExpiry = expiry;
              return expiry <= Date.now() ? expired : { status: 'ready', pin, expiresAt: expiry };
            }),
            catchError((error: unknown) =>
              of(
                error instanceof HttpErrorResponse &&
                  error.status === 409 &&
                  knownExpiry > 0 &&
                  knownExpiry <= Date.now()
                  ? expired
                  : unavailable,
              ),
            ),
          ),
        ),
        switchMap((result) =>
          result.status === 'ready'
            ? concat(
                of(result),
                timer(Math.max(0, result.expiresAt - Date.now())).pipe(map(() => expired)),
              )
            : of(result),
        ),
        takeWhile((result) => result.status === 'ready', true),
      );
    },
  });

  protected readonly detailError = computed(() => {
    const error = this.detail.error();
    return error instanceof HttpErrorResponse && error.status === 404
      ? 'No encontramos ese pedido en tu cuenta.'
      : 'No se pudo cargar el pedido.';
  });

  constructor() {
    if (this.deliveryPinEnabled) {
      effect((onCleanup) => {
        if (!this.viewActive() || !this.foreground() || !this.inProgress()) return;
        const refresh = interval(refreshInterval).subscribe(() => this.detail.reload());
        onCleanup(() => refresh.unsubscribe());
      });
    }
  }

  ionViewWillEnter() {
    this.viewActive.set(true);
    const resource = this.id() === null ? this.list : this.detail;
    resource.reload();
  }

  ionViewWillLeave() {
    this.viewActive.set(false);
    this.hidePin();
  }

  ionViewDidEnter() {
    this.heading().nativeElement.focus({ preventScroll: true });
  }

  protected togglePin() {
    if (this.pinScope()) this.pinOpen.update((open) => !open);
  }

  protected hidePin() {
    if (!this.deliveryPinEnabled) return;
    this.pinOpen.set(false);
    // Ionic detaches the leaving page before it fires ionViewWillLeave.
    this.changeDetector.detectChanges();
  }

  protected onVisibilityChange() {
    const visible = !this.document.hidden;
    this.foreground.set(visible);
    if (!visible) this.hidePin();
    if (visible && this.viewActive() && this.deliveryPinEnabled) this.detail.reload();
  }

  protected changePage(offset: number) {
    this.page.update((page) => page + offset);
  }

  protected async logout() {
    if (this.logoutBusy()) return;
    this.logoutBusy.set(true);
    this.logoutError.set('');
    try {
      await firstValueFrom(this.session.logout());
      await this.router.navigateByUrl('/', { replaceUrl: true });
    } catch {
      this.logoutError.set('No se pudo cerrar la sesión. Inténtalo de nuevo.');
    } finally {
      this.logoutBusy.set(false);
    }
  }
}
