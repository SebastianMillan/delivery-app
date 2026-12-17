import { ChangeDetectionStrategy, Component, input, output } from '@angular/core';

@Component({
  selector: 'app-cart-quantity',
  changeDetection: ChangeDetectionStrategy.OnPush,
  host: { class: 'inline-flex items-center gap-1' },
  template: `
    @if (quantity() > 0) {
      <button
        type="button"
        class="shop-link min-w-11 justify-center border border-line disabled:opacity-50"
        [attr.aria-label]="(quantity() === 1 ? 'Quitar ' : 'Reducir cantidad de ') + name()"
        [disabled]="busy()"
        (click)="step.emit(-1)"
      >
        −
      </button>
    }
    <span
      class="min-w-6 text-center text-sm tabular-nums"
      [class.sr-only]="quantity() === 0"
      aria-live="polite"
    >
      {{ quantity() }}<span class="sr-only"> unidades de {{ name() }} en el carrito</span>
    </span>
    <button
      type="button"
      class="shop-link min-w-11 justify-center border border-line disabled:opacity-50"
      [attr.aria-label]="
        quantity() ? 'Aumentar cantidad de ' + name() : 'Añadir ' + name() + ' al carrito'
      "
      [disabled]="busy() || !canIncrease() || quantity() >= 25"
      (click)="step.emit(1)"
    >
      +
    </button>
  `,
})
export class CartQuantity {
  readonly name = input.required<string>();
  readonly quantity = input.required<number>();
  readonly busy = input(false);
  readonly canIncrease = input(true);
  readonly step = output<-1 | 1>();
}
