import { CurrencyPipe, DatePipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, input } from '@angular/core';
import { ORDER_STATE_LABEL, OrderSummary } from './customer-orders';

@Component({
  selector: 'app-order-progress',
  imports: [CurrencyPipe, DatePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @let current = order();
    <div
      class="grid gap-1 rounded-xl border border-line bg-panel p-3 text-sm"
      [class.border-l-4]="!current.incidentOpen"
      [class.border-l-gold]="!current.incidentOpen"
      aria-live="polite"
    >
      <p class="text-muted">
        Pedido #{{ current.id }} · {{ current.restaurantName ?? 'Restaurante' }}
      </p>
      <div class="flex flex-wrap items-baseline justify-between gap-x-3 gap-y-1">
        <p class="font-semibold" [class.text-gold]="!current.incidentOpen">
          {{ current.incidentOpen ? 'Con incidencia · ' : '' }}{{ labels[current.stateOrder] }}
        </p>
        <p class="shrink-0 font-semibold tabular-nums">
          {{ current.total | currency: current.currency }}
        </p>
      </div>
      <p class="text-muted">
        Entrega estimada:
        @if (current.estimatedUntil && !current.incidentOpen) {
          hasta {{ current.estimatedUntil | date: 'shortTime' }}
        } @else {
          por confirmar
        }
      </p>
    </div>
  `,
})
export class OrderProgress {
  readonly order = input.required<OrderSummary>();
  protected readonly labels = ORDER_STATE_LABEL;
}
