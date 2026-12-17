import { CurrencyPipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, input } from '@angular/core';
import type { components } from '../../../../../contracts/generated/api-v1';

@Component({
  selector: 'app-checkout-totals',
  imports: [CurrencyPipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @let price = totals();
    <dl class="grid gap-2 border-y border-line py-4 text-sm tabular-nums">
      <div class="flex justify-between gap-3">
        <dt>Subtotal</dt>
        <dd>{{ price.subtotalMinor / 100 | currency: price.currency }}</dd>
      </div>
      <div class="flex justify-between gap-3">
        <dt>Envío</dt>
        <dd>{{ price.deliveryFeeMinor / 100 | currency: price.currency }}</dd>
      </div>
      <div class="flex justify-between gap-3 text-muted">
        <dt>Impuestos incluidos</dt>
        <dd>{{ price.taxIncludedMinor / 100 | currency: price.currency }}</dd>
      </div>
      <div class="flex items-baseline justify-between gap-3 font-semibold text-gold">
        <dt class="text-base">Total</dt>
        <dd class="font-display text-3xl">
          {{ price.totalMinor / 100 | currency: price.currency }}
        </dd>
      </div>
    </dl>
  `,
})
export class CheckoutTotals {
  readonly totals = input.required<components['schemas']['Totals']>();
}
