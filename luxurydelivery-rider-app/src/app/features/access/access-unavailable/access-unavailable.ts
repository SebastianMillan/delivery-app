import { ChangeDetectionStrategy, Component } from '@angular/core';

@Component({
  selector: 'rider-access-unavailable',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <section class="panel">
      <p class="eyebrow">Área de repartidores</p>
      <h1>Acceso aún no disponible</h1>
      <p class="muted">
        La activación por invitación se habilitará cuando se integre el acceso de reparto.
      </p>
    </section>
  `,
})
export class AccessUnavailable {}
