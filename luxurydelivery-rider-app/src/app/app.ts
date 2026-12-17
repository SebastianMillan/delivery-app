import { ChangeDetectionStrategy, Component } from '@angular/core';
import { RouterOutlet } from '@angular/router';
import { IonApp } from '@ionic/angular/ion-app';
import { IonContent } from '@ionic/angular/ion-content';

@Component({
  imports: [IonApp, IonContent, RouterOutlet],
  selector: 'rider-root',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <ion-app>
      <ion-content role="presentation">
        <div class="shell">
          <header class="brand">
            <img src="luxury-mark.svg" width="48" height="48" alt="" />
            <div>
              <span class="eyebrow">Luxury Delivery</span>
              <span class="brand-name">Reparto</span>
            </div>
          </header>
          <main>
            <router-outlet />
          </main>
        </div>
      </ion-content>
    </ion-app>
  `,
})
export class App {}
