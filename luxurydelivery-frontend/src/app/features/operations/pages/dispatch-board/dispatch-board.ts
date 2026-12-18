import { DatePipe, NgTemplateOutlet } from '@angular/common';
import { HttpErrorResponse } from '@angular/common/http';
import {
  afterNextRender, ChangeDetectionStrategy, Component, computed, DestroyRef, ElementRef,
  inject, Injector, signal, viewChild,
} from '@angular/core';
import { rxResource, takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { RouterLink } from '@angular/router';
import { catchError, finalize, forkJoin, map, of, tap } from 'rxjs';
import { Auth } from '../../../../core/services/auth';
import { Logout } from '../../../auth/logout/logout';
import { CatalogApi } from '../../../catalog/catalog-api';
import { ORDER_PHASES } from '../../order-phases';
import { CreateOffer, DispatchApi, DispatchOffer, DispatchOrder } from '../../services/dispatch-api';
import { watchOrderUpdates } from '../../services/order-updates';

type PendingOffer = {
  restaurantId: string;
  orderId: string;
  sessionRevision: number;
  command: CreateOffer;
};

@Component({
  selector: 'app-dispatch-board',
  imports: [DatePipe, NgTemplateOutlet, RouterLink, Logout],
  templateUrl: './dispatch-board.html',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class DispatchBoard {
  private readonly api = inject(DispatchApi);
  private readonly auth = inject(Auth);
  private readonly catalog = inject(CatalogApi);
  private readonly destroy = inject(DestroyRef);
  private readonly injector = inject(Injector);
  private readonly heading = viewChild.required<ElementRef<HTMLElement>>('heading');
  private readonly detailHeading = viewChild<ElementRef<HTMLElement>>('detailHeading');
  private readonly refreshButton = viewChild<ElementRef<HTMLButtonElement>>('refreshButton');
  private readonly refreshVersion = signal(0);
  private readonly preferredSiteId = signal('');

  protected readonly phases = ORDER_PHASES;
  protected readonly dispatchStatuses: Record<DispatchOrder['dispatchStatus'], string> = {
    UNASSIGNED: 'Sin asignación', OFFERED: 'Con ofertas', ASSIGNED: 'Asignado', CLOSED: 'Cerrado',
  };
  protected readonly offerStatuses: Record<DispatchOffer['status'], string> = {
    PENDING: 'Pendiente', ACCEPTED: 'Aceptada', DECLINED: 'Rechazada', EXPIRED: 'Vencida', INVALIDATED: 'Invalidada',
  };
  protected readonly selectedId = signal('');
  protected readonly queuePage = signal(0);
  protected readonly riderPage = signal(0);
  protected readonly offerPage = signal(0);
  protected readonly sending = signal(false);
  protected readonly retry = signal<PendingOffer | null>(null);
  protected readonly locked = computed(() => this.sending() || this.retry() !== null);
  protected readonly needsReload = signal(false);
  protected readonly actionError = signal('');
  protected readonly notice = signal('');

  protected readonly sites = rxResource({ stream: () => this.api.sites() });
  protected readonly site = computed(() => {
    if (!this.sites.hasValue()) return undefined;
    const sites = this.sites.value();
    return sites.find((site) => site.restaurantId === this.preferredSiteId())
      ?? sites.find((site) => site.canWrite) ?? sites[0];
  });
  protected readonly siteNames = rxResource({
    params: () => this.sites.hasValue() && this.sites.value().length ? this.sites.value() : undefined,
    stream: ({ params }) => forkJoin(params.map(({ restaurantId }) => this.catalog.site(restaurantId).pipe(
      map((site) => [restaurantId, site.name] as const),
      catchError(() => of(null)),
    ))).pipe(map((names) => new Map(names.filter((name) => name !== null)))),
  });
  protected readonly queue = rxResource({
    params: () => {
      const site = this.site();
      return site && { restaurantId: site.restaurantId, page: this.queuePage(), refresh: this.refreshVersion() };
    },
    stream: ({ params }) => this.api.list(params.restaurantId, params.page),
  });
  protected readonly detail = rxResource({
    params: () => {
      const site = this.site();
      const orderId = this.selectedId();
      // In Angular 21, undefined params discard a result but do not abort the active HTTP stream.
      return site && orderId ? { restaurantId: site.restaurantId, orderId, refresh: this.refreshVersion() } : null;
    },
    stream: ({ params }) => params ? this.api.detail(params.restaurantId, params.orderId).pipe(tap(() => {
      // Automatic reads are paused after a conflict; only a successful manual read unlocks the order.
      if (this.needsReload()) {
        this.needsReload.set(false);
        this.actionError.set('');
      }
    })) : of(undefined),
  });
  protected readonly offerable = computed(() => {
    if (!this.site()?.canWrite || !this.detail.hasValue()) return false;
    const order = this.detail.value();
    // shortcut: the v1 DISPATCH projection always returns [] until it advertises DSP actions.
    return (order.state === 'IN_KITCHEN' || order.state === 'READY')
      && (order.dispatchStatus === 'UNASSIGNED' || order.dispatchStatus === 'OFFERED');
  });
  protected readonly riders = rxResource({
    params: () => this.offerable()
      ? { restaurantId: this.site()!.restaurantId, page: this.riderPage(), refresh: this.refreshVersion() }
      : null,
    stream: ({ params }) => params ? this.api.eligibleRiders(params.restaurantId, params.page) : of(undefined),
  });
  private readonly loadedOrderId = computed(() => this.detail.hasValue() ? this.detail.value().orderId : undefined);
  protected readonly offers = rxResource({
    params: () => {
      const site = this.site();
      const orderId = this.loadedOrderId();
      return site?.canWrite && orderId
        ? { restaurantId: site.restaurantId, orderId, page: this.offerPage(), refresh: this.refreshVersion() }
        : null;
    },
    stream: ({ params }) => params ? this.api.offers(params.restaurantId, params.orderId, params.page) : of(undefined),
  });
  private readonly clearOrderUpdates = watchOrderUpdates(
    () => this.site()?.restaurantId,
    () => this.locked() || this.needsReload() || this.queue.isLoading()
      || this.detail.isLoading() || this.offers.isLoading(),
    () => {
      this.queue.reload();
      if (this.selectedId()) {
        if (this.site()?.canWrite && this.detail.hasValue()) this.offers.reload();
        this.detail.reload();
      }
    },
  );

  constructor() {
    afterNextRender(() => this.heading().nativeElement.focus());
  }

  protected selectSite(restaurantId: string): void {
    if (this.locked() || restaurantId === this.site()?.restaurantId
      || !this.sites.hasValue() || !this.sites.value().some((site) => site.restaurantId === restaurantId)) return;
    this.preferredSiteId.set(restaurantId);
    this.queuePage.set(0);
    this.selectOrder('');
  }

  protected openOrder(orderId: string): void {
    if (this.locked() || !this.queue.hasValue() || !this.queue.value().items.some((order) => order.orderId === orderId)) return;
    if (orderId !== this.selectedId()) this.selectOrder(orderId);
    this.focusDetail();
  }

  protected refresh(): void {
    if (this.sending()) return;
    this.clearOrderUpdates();
    if (!this.retry() && !this.needsReload()) this.actionError.set('');
    this.notice.set('');
    this.refreshVersion.update((version) => version + 1);
  }

  protected submitOffer(riderId: string): void {
    if (this.locked() || this.needsReload() || this.detail.isLoading() || !this.offerable() || !this.detail.hasValue()
      || !this.riders.hasValue() || !this.riders.value().items.some((rider) => rider.riderId === riderId)) return;
    const { restaurantId, orderId, version } = this.detail.value();
    this.send({
      restaurantId, orderId, sessionRevision: this.auth.sessionRevision,
      command: { riderId, expectedVersion: version, requestId: crypto.randomUUID() },
    });
  }

  protected retryOffer(): void {
    const pending = this.retry();
    if (pending && !this.sending() && this.site()?.canWrite) this.send(pending);
  }

  protected readError(error: Error | undefined, fallback: string): string {
    switch (this.httpStatus(error)) {
      case 0: return 'No se pudo conectar con el servidor. Inténtalo de nuevo.';
      case 401: return 'Tu sesión ya no es válida. Vuelve a iniciar sesión.';
      case 403: return 'Tu cuenta no tiene acceso a esta operación de despacho.';
      case 404: return 'El recurso de despacho no está disponible para esta sede o cuenta.';
      default: return fallback;
    }
  }

  private selectOrder(orderId: string): void {
    this.selectedId.set(orderId);
    this.riderPage.set(0);
    this.offerPage.set(0);
    this.needsReload.set(false);
    this.actionError.set('');
    this.notice.set('');
  }

  private send(pending: PendingOffer): void {
    const { restaurantId, orderId, sessionRevision, command } = pending;
    if (sessionRevision !== this.auth.sessionRevision
      || restaurantId !== this.site()?.restaurantId || orderId !== this.selectedId()) return;
    this.sending.set(true);
    this.actionError.set('');
    this.notice.set('');
    this.api.createOffer(orderId, command).pipe(
      takeUntilDestroyed(this.destroy),
      finalize(() => this.sending.set(false)),
    ).subscribe({
      next: (offer) => {
        if (sessionRevision !== this.auth.sessionRevision) return;
        if (!offer || offer.orderId !== orderId || offer.restaurantId !== restaurantId || offer.riderId !== command.riderId) {
          this.uncertain(pending);
          return;
        }
        this.retry.set(null);
        this.offerPage.set(0);
        this.riderPage.set(0);
        this.clearOrderUpdates();
        this.refreshVersion.update((version) => version + 1);
        this.notice.set(`Oferta registrada para el rider #${offer.riderId}: ${this.offerStatuses[offer.status]}.`);
        this.focusDetail();
      },
      error: (error: Error) => {
        if (sessionRevision !== this.auth.sessionRevision) return;
        const status = this.httpStatus(error);
        if (status === undefined || status === 0 || status === 408 || status >= 500 || (status >= 200 && status < 300)) {
          this.uncertain(pending);
          return;
        }
        this.retry.set(null);
        this.needsReload.set(true);
        this.actionError.set(status === 409
          ? 'El pedido o la disponibilidad cambiaron. Actualiza el tablero antes de decidir otra oferta.'
          : this.readError(error, 'No se pudo emitir la oferta. Actualiza los datos antes de volver a intentarlo.'));
        afterNextRender(() => this.refreshButton()?.nativeElement.focus(), { injector: this.injector });
      },
    });
  }

  private uncertain(pending: PendingOffer): void {
    this.retry.set(pending);
    this.actionError.set('El servidor no confirmó el resultado. Puedes actualizar el historial o reenviar la misma oferta.');
    this.focusDetail();
  }

  private focusDetail(): void {
    afterNextRender(() => this.detailHeading()?.nativeElement.focus(), { injector: this.injector });
  }

  private httpStatus(error: Error | undefined): number | undefined {
    return error instanceof HttpErrorResponse ? error.status : undefined;
  }
}
