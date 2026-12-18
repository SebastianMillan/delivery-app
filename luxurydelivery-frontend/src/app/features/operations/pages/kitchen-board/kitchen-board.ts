import { DatePipe } from '@angular/common';
import { HttpErrorResponse } from '@angular/common/http';
import {
  afterNextRender, ChangeDetectionStrategy, Component, computed, DestroyRef, ElementRef,
  inject, Injector, signal, viewChild,
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { RouterLink } from '@angular/router';
import { catchError, finalize, forkJoin, map, of, Subscription } from 'rxjs';
import { Logout } from '../../../auth/logout/logout';
import { CatalogApi } from '../../../catalog/catalog-api';
import { KitchenLines } from '../../components/kitchen-lines';
import { ORDER_PHASES } from '../../order-phases';
import { KitchenAction, KitchenApi, KitchenCommand, KitchenOrder, KitchenPage, KitchenSite } from '../../services/kitchen-api';
import { watchOrderUpdates } from '../../services/order-updates';

type PendingCommand = { orderId: string; command: KitchenCommand };

@Component({
  selector: 'app-kitchen-board',
  imports: [DatePipe, RouterLink, Logout, KitchenLines],
  templateUrl: './kitchen-board.html',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class KitchenBoard {
  private readonly api = inject(KitchenApi);
  private readonly catalog = inject(CatalogApi);
  private readonly destroy = inject(DestroyRef);
  private readonly injector = inject(Injector);
  private readonly heading = viewChild.required<ElementRef<HTMLElement>>('heading');
  private readonly detailHeading = viewChild<ElementRef<HTMLElement>>('detailHeading');
  private readonly reloadButton = viewChild<ElementRef<HTMLButtonElement>>('reloadButton');
  private readonly reasonInput = viewChild<ElementRef<HTMLTextAreaElement>>('reasonInput');
  private queueRead?: Subscription;
  private detailRead?: Subscription;
  private pageNumber = 0;

  protected readonly phases = ORDER_PHASES;
  protected readonly sites = signal<KitchenSite[]>([]);
  protected readonly siteNames = signal(new Map<string, string>());
  protected readonly restaurantId = signal('');
  protected readonly site = computed(() => this.sites().find((site) => site.restaurantId === this.restaurantId()));
  protected readonly queue = signal<KitchenPage | null>(null);
  protected readonly selectedId = signal('');
  protected readonly order = signal<KitchenOrder | null>(null);
  protected readonly loadingSites = signal(false);
  protected readonly loadingQueue = signal(false);
  protected readonly loadingDetail = signal(false);
  protected readonly sending = signal(false);
  protected readonly retry = signal<PendingCommand | null>(null);
  protected readonly needsReload = signal(false);
  protected readonly locked = computed(() => this.sending() || this.retry() !== null);
  protected readonly sitesError = signal('');
  protected readonly queueError = signal('');
  protected readonly detailError = signal('');
  protected readonly actionError = signal('');
  protected readonly notice = signal('');
  protected readonly rejecting = signal(false);
  private readonly clearOrderUpdates = watchOrderUpdates(
    () => this.site()?.restaurantId,
    () => this.locked() || this.needsReload() || this.loadingQueue() || this.loadingDetail(),
    () => this.recheckOrders(),
  );

  constructor() {
    afterNextRender(() => this.heading().nativeElement.focus());
    this.loadSites();
  }

  protected loadSites(): void {
    this.loadingSites.set(true);
    this.sitesError.set('');
    this.api.sites().pipe(
      takeUntilDestroyed(this.destroy),
      finalize(() => this.loadingSites.set(false)),
    ).subscribe({
      next: (sites) => {
        this.sites.set(sites);
        const preferred = sites.find((site) => site.canWrite) ?? sites[0];
        if (!preferred) return;
        this.selectSite(preferred.restaurantId);
        forkJoin(sites.map(({ restaurantId }) => this.catalog.site(restaurantId).pipe(
          map((site) => [restaurantId, site.name] as const),
          catchError(() => of(null)),
        ))).pipe(takeUntilDestroyed(this.destroy)).subscribe((results) => {
          this.siteNames.set(new Map(results.filter((site) => site !== null)));
        });
      },
      error: (error: unknown) => this.sitesError.set(this.errorMessage(error, 'No se pudieron consultar tus sedes.')),
    });
  }

  protected selectSite(restaurantId: string): void {
    if (this.locked() || restaurantId === this.restaurantId()
      || !this.sites().some((site) => site.restaurantId === restaurantId)) return;
    this.detailRead?.unsubscribe();
    this.restaurantId.set(restaurantId);
    this.selectedId.set('');
    this.order.set(null);
    this.detailError.set('');
    this.actionError.set('');
    this.notice.set('');
    this.needsReload.set(false);
    this.rejecting.set(false);
    this.loadQueue(0);
  }

  protected reload(): void {
    if (this.locked()) return;
    this.clearOrderUpdates();
    this.notice.set('');
    this.loadQueue();
    if (this.selectedId()) this.loadDetail(this.selectedId());
  }

  protected paginate(page: number): void {
    if (!this.locked() && !this.loadingQueue()) this.loadQueue(page);
  }

  protected openOrder(orderId: string): void {
    if (this.locked() || !this.queue()?.items.some((order) => order.orderId === orderId)) return;
    this.notice.set('');
    this.loadDetail(orderId);
  }

  protected canAct(action: KitchenAction): boolean {
    return this.site()?.canWrite === true && this.order()?.availableActions.includes(action) === true;
  }

  protected startReject(): void {
    if (!this.canAct('REJECT') || this.locked() || this.needsReload()) return;
    this.rejecting.set(true);
    afterNextRender(() => this.reasonInput()?.nativeElement.focus(), { injector: this.injector });
  }

  protected cancelReject(): void {
    this.rejecting.set(false);
    this.focusDetail();
  }

  protected act(action: KitchenAction, rawReason = ''): void {
    const order = this.order();
    if (!order || !this.canAct(action) || this.locked() || this.needsReload()) return;
    const reason = rawReason.trim();
    if (action === 'REJECT' && (!reason || reason.length > 300)) {
      this.actionError.set('Indica un motivo de rechazo de hasta 300 caracteres.');
      this.reasonInput()?.nativeElement.focus();
      return;
    }

    const versioned = { requestId: crypto.randomUUID(), expectedVersion: order.version };
    const command: KitchenCommand = action === 'REJECT' ? { ...versioned, action, reason } : { ...versioned, action };
    this.send({ orderId: order.orderId, command });
  }

  protected retryAction(): void {
    const retry = this.retry();
    if (retry && !this.sending()) this.send(retry);
  }

  protected checkStatus(): void {
    if (this.sending()) return;
    this.retry.set(null);
    this.reload();
  }

  private recheckOrders(): void {
    this.loadQueue(this.pageNumber, true);
    if (this.selectedId()) this.loadDetail(this.selectedId(), true);
  }

  private loadQueue(page = this.pageNumber, background = false): void {
    this.queueRead?.unsubscribe();
    const restaurantId = this.restaurantId();
    this.pageNumber = page;
    if (!background) this.queue.set(null);
    this.queueError.set('');
    this.loadingQueue.set(true);
    this.queueRead = this.api.list(restaurantId, page).pipe(
      takeUntilDestroyed(this.destroy),
      finalize(() => this.loadingQueue.set(false)),
    ).subscribe({
      next: (result) => this.queue.set({
        ...result, items: result.items.filter((order) => order.view === 'KITCHEN' && order.restaurantId === restaurantId),
      }),
      error: (error: unknown) => {
        this.queue.set(null);
        this.queueError.set(this.errorMessage(error, 'No se pudo cargar la cola de cocina.'));
      },
    });
  }

  private loadDetail(orderId: string, background = false): void {
    this.detailRead?.unsubscribe();
    if (!background) {
      this.selectedId.set(orderId);
      this.order.set(null);
      this.actionError.set('');
      this.rejecting.set(false);
    }
    this.detailError.set('');
    this.loadingDetail.set(true);
    this.detailRead = this.api.detail(orderId).pipe(
      takeUntilDestroyed(this.destroy),
      finalize(() => this.loadingDetail.set(false)),
    ).subscribe({
      next: (order) => {
        if (!this.accepts(order, orderId)) {
          this.order.set(null);
          this.detailError.set('El pedido no está disponible en esta sede.');
          if (!background) this.focusDetail();
          return;
        }
        this.order.set(order);
        if (!this.canAct('REJECT')) this.rejecting.set(false);
        if (!background) {
          this.needsReload.set(false);
          this.focusDetail();
        }
      },
      error: (error: unknown) => {
        this.order.set(null);
        this.detailError.set(this.errorMessage(error, 'No se pudo cargar el detalle del pedido.'));
        if (!background) this.focusDetail();
      },
    });
  }

  private send(pending: PendingCommand): void {
    this.detailRead?.unsubscribe();
    this.sending.set(true);
    this.notice.set('');
    this.actionError.set('');
    this.api.act(pending.orderId, pending.command).pipe(
      takeUntilDestroyed(this.destroy),
      finalize(() => this.sending.set(false)),
    ).subscribe({
      next: (order) => {
        this.retry.set(null);
        this.rejecting.set(false);
        if (!this.accepts(order, pending.orderId)) {
          this.reloadAfterConflict('No se pudo verificar el estado del pedido. Recarga antes de continuar.');
          return;
        }
        this.order.set(order);
        this.notice.set(`Pedido #${order.orderId} actualizado: ${this.phases[order.state]}.`);
        if (this.clearOrderUpdates()) this.recheckOrders();
        else this.loadQueue();
        this.focusDetail();
      },
      error: (error: unknown) => {
        if (error instanceof HttpErrorResponse && (error.status === 0 || error.status >= 500)) {
          this.retry.set(pending);
          this.actionError.set('El servidor no confirmó el resultado. Puedes reenviar la misma acción o consultar el estado.');
          this.focusDetail();
          return;
        }
        this.retry.set(null);
        if (error instanceof HttpErrorResponse && error.status === 409) {
          this.reloadAfterConflict('El pedido cambió o venció el plazo. Recarga el detalle antes de decidir otra acción.');
          return;
        }
        if (error instanceof HttpErrorResponse && [401, 403, 404].includes(error.status)) {
          this.order.set(null);
          this.rejecting.set(false);
          this.loadQueue();
        }
        this.actionError.set(this.errorMessage(error, 'El servidor no aceptó la acción.'));
        this.focusDetail();
      },
    });
  }

  private accepts(order: KitchenOrder, orderId: string): boolean {
    return order.view === 'KITCHEN' && order.orderId === orderId && order.restaurantId === this.restaurantId();
  }

  private reloadAfterConflict(message: string): void {
    this.needsReload.set(true);
    this.actionError.set(message);
    afterNextRender(() => this.reloadButton()?.nativeElement.focus(), { injector: this.injector });
  }

  private focusDetail(): void {
    afterNextRender(() => this.detailHeading()?.nativeElement.focus(), { injector: this.injector });
  }

  private errorMessage(error: unknown, fallback: string): string {
    if (!(error instanceof HttpErrorResponse)) return fallback;
    switch (error.status) {
      case 0: return 'No se pudo conectar con el servidor. Inténtalo de nuevo.';
      case 401: return 'Tu sesión ya no es válida. Vuelve a iniciar sesión.';
      case 403: return 'Tu cuenta no tiene permiso para esta operación de cocina.';
      case 404: return 'La sede o el pedido no están disponibles para tu cuenta.';
      case 422: return error.error?.code === 'order.invalid-reason'
        ? 'Indica un motivo de rechazo de hasta 300 caracteres.'
        : fallback;
      default: return fallback;
    }
  }
}
