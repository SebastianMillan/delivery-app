import { CurrencyPipe, DatePipe } from '@angular/common';
import { HttpErrorResponse } from '@angular/common/http';
import { Component, computed, ElementRef, inject, signal, viewChild } from '@angular/core';
import { rxResource, toSignal } from '@angular/core/rxjs-interop';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { IonContent } from '@ionic/angular/ion-content';
import { firstValueFrom } from 'rxjs';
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

@Component({
  imports: [CurrencyPipe, DatePipe, IonContent, OrderProgress, RouterLink],
  templateUrl: './orders.page.html',
})
export class OrdersPage {
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);
  private readonly session = inject(CustomerSession);
  private readonly api = inject(CustomerOrders);
  private readonly heading = viewChild.required<ElementRef<HTMLHeadingElement>>('heading');
  private readonly params = toSignal(this.route.paramMap, {
    initialValue: this.route.snapshot.paramMap,
  });

  protected readonly id = computed(() => this.params().get('id'));
  protected readonly profile = this.session.profile;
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
      return this.session.profile() && id && /^[1-9]\d*$/.test(id) ? id : undefined;
    },
    stream: ({ params }) => this.api.detail(params),
  });

  protected readonly detailError = computed(() => {
    const error = this.detail.error();
    return error instanceof HttpErrorResponse && error.status === 404
      ? 'No encontramos ese pedido en tu cuenta.'
      : 'No se pudo cargar el pedido.';
  });

  ionViewWillEnter() {
    const resource = this.id() === null ? this.list : this.detail;
    resource.reload();
  }

  ionViewDidEnter() {
    this.heading().nativeElement.focus({ preventScroll: true });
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
