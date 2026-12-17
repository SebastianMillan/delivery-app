import { Component, input } from '@angular/core';

@Component({
  selector: 'app-entity-icon',
  host: { class: 'inline-grid place-items-center', 'aria-hidden': 'true' },
  template: `
    @switch (icon()) {
      @case ('food') {
        <svg class="size-4" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round">
          <path d="M4 3v5a3 3 0 0 0 6 0V3M7 3v18m13 0V3c-3.5 0-5 4-5 8v2h5" />
        </svg>
      }
      @case ('drink') {
        <svg class="size-4" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round">
          <path d="M8 3h8l1 5a5 5 0 0 1-10 0l1-5Zm-1 5h10m-5 5v8m-4 0h8" />
        </svg>
      }
      @default {
        <i [class]="'pi ' + icon()"></i>
      }
    }
  `
})
export class EntityIcon {
  readonly icon = input.required<string>();
}
