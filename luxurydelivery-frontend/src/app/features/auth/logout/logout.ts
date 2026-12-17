import { Component, inject, signal } from '@angular/core';
import { Router } from '@angular/router';
import { firstValueFrom } from 'rxjs';
import { Auth } from '../../../core/services/auth';

@Component({
  selector: 'app-logout',
  template: `
    <button type="button"
      class="admin-focus inline-flex min-h-11 items-center gap-2 rounded-lg border border-white/15 px-3 text-sm text-slate-200 hover:bg-white/5 disabled:opacity-60"
      [disabled]="pending()" (click)="logout()">
      <i class="pi pi-sign-out" aria-hidden="true"></i>
      {{ pending() ? 'Cerrando…' : 'Cerrar sesión' }}
    </button>
    @if (error()) {
      <p class="mt-1 text-sm text-rose-200" role="alert">{{ error() }}</p>
    }
  `
})
export class Logout {
  private readonly auth = inject(Auth);
  private readonly router = inject(Router);
  readonly pending = signal(false);
  readonly error = signal('');

  async logout(): Promise<void> {
    if (this.pending()) return;

    this.error.set('');
    this.pending.set(true);
    try {
      await firstValueFrom(this.auth.logout());
      await this.router.navigate(['/login'], { replaceUrl: true });
    } catch {
      this.error.set('No se pudo cerrar la sesión. Inténtalo de nuevo.');
    } finally {
      this.pending.set(false);
    }
  }
}
