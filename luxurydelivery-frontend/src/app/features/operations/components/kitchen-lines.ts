import { ChangeDetectionStrategy, Component, input } from '@angular/core';

@Component({
  selector: 'app-kitchen-lines',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <ul class="list-disc space-y-1 pl-5 text-slate-200">
      @for (line of lines(); track $index) {
        <li>{{ line.quantity }} × {{ line.name }}</li>
      } @empty {
        <li>El pedido no tiene líneas.</li>
      }
    </ul>
  `,
})
export class KitchenLines {
  readonly lines = input.required<readonly { name: string; quantity: number }[]>();
}
