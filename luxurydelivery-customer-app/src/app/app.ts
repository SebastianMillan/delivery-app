import { ChangeDetectionStrategy, Component, inject } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { RouterLink, RouterLinkActive } from '@angular/router';
import { IonApp } from '@ionic/angular/ion-app';
import { IonIcon } from '@ionic/angular/ion-icon';
import { IonRouterOutlet } from '@ionic/angular/ion-router-outlet';
import { cartOutline, personOutline } from 'ionicons/icons';
import { CustomerSession } from './core/auth/customer-session';

@Component({
  selector: 'app-root',
  imports: [IonApp, IonIcon, IonRouterOutlet, RouterLink, RouterLinkActive],
  template: `
    <ion-app>
      <div class="relative min-h-0 flex-1"><ion-router-outlet /></div>
      <nav
        class="border-t border-line bg-rail px-4 pt-1 pb-[max(.25rem,var(--ion-safe-area-bottom,0px))]"
        aria-label="Carrito y cuenta"
      >
        <div class="mx-auto grid max-w-sm grid-cols-2 justify-items-center gap-2">
          <a
            class="shop-link w-24 justify-center"
            routerLink="/carrito"
            routerLinkActive="bg-panel"
            ariaCurrentWhenActive="page"
            aria-label="Carrito"
          >
            <ion-icon class="size-6" [icon]="icons.cartOutline" aria-hidden="true" />
          </a>
          <a
            class="shop-link w-24 justify-center"
            [routerLink]="profile() ? '/perfil' : '/login'"
            routerLinkActive="bg-panel"
            ariaCurrentWhenActive="page"
            [attr.aria-label]="profile() ? 'Mi perfil' : 'Iniciar sesión'"
          >
            <ion-icon class="size-6" [icon]="icons.personOutline" aria-hidden="true" />
          </a>
        </div>
      </nav>
    </ion-app>
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class App {
  private readonly session = inject(CustomerSession);
  protected readonly profile = this.session.profile;
  protected readonly icons = { cartOutline, personOutline };

  constructor() {
    this.session
      .restore()
      .pipe(takeUntilDestroyed())
      .subscribe({ error: () => {} });
  }
}
