import { ChangeDetectionStrategy, Component, computed, inject, input } from '@angular/core';
import { rxResource } from '@angular/core/rxjs-interop';
import { RouterLink } from '@angular/router';
import { catchError, exhaustMap, interval, of, startWith } from 'rxjs';
import { CustomerSession } from '../../core/auth/customer-session';
import { CustomerOrders, isOrderInProgress } from './customer-orders';
import { OrderProgress } from './order-progress';

@Component({
  selector: 'app-current-order',
  imports: [OrderProgress, RouterLink],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (orderInProgress(); as order) {
      <a class="mt-3 block max-w-md rounded-xl" [routerLink]="['/pedidos', order.id]">
        <app-order-progress [order]="order" />
      </a>
    }
  `,
})
export class CurrentOrder {
  private readonly profile = inject(CustomerSession).profile;
  private readonly orders = inject(CustomerOrders);
  readonly visible = input.required<boolean>();

  private readonly currentOrder = rxResource({
    params: () => (this.visible() ? this.profile()?.username : undefined),
    stream: () =>
      interval(30_000).pipe(
        startWith(0),
        exhaustMap(() => this.orders.current().pipe(catchError(() => of(null)))),
      ),
  });

  protected readonly orderInProgress = computed(() => {
    const order = this.currentOrder.hasValue() ? this.currentOrder.value() : null;
    return order && isOrderInProgress(order.stateOrder) ? order : null;
  });
}
