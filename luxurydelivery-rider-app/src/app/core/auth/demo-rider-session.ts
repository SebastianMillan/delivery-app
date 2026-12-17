import { computed, Injectable, InjectionToken, signal } from '@angular/core';

export const DISPATCH_TEST_ACCESS = new InjectionToken<(token: string) => Promise<string | null>>(
  'DISPATCH_TEST_ACCESS',
);

const invitations = new Map([
  ['DEMO-ALBA', { name: 'Alba Demo', riderId: '105', enabled: true }],
  ['DEMO-MATEO', { name: 'Mateo Demo', riderId: '106', enabled: true }],
  ['DEMO-BAJA', { name: 'Rider inactivo', enabled: false }],
]);

interface DemoShiftState {
  readonly kind: 'mock';
  readonly riderId: string;
  readonly riderName: string;
  readonly available: boolean;
}

interface DispatchSession {
  readonly kind: 'dispatch';
  readonly riderId: string;
  readonly token: string;
}

@Injectable({ providedIn: 'root' })
export class DemoRiderSession {
  // shortcut: las sesiones de prueba viven en memoria hasta integrar AUTH-02.
  private readonly current = signal<DemoShiftState | DispatchSession | null>(null);
  readonly shift = computed(() => {
    const state = this.current();
    return state?.kind === 'mock' ? state : null;
  });
  readonly dispatch = computed(() => {
    const state = this.current();
    return state?.kind === 'dispatch' ? state : null;
  });

  activate(code: string): boolean {
    const invitation = invitations.get(code.trim());
    if (this.current() || !invitation?.enabled || !invitation.riderId) {
      return false;
    }

    this.current.set({
      kind: 'mock',
      riderId: invitation.riderId,
      riderName: invitation.name,
      available: false,
    });
    return true;
  }

  openDispatch(riderId: string, token: string): void {
    this.current.set({ kind: 'dispatch', riderId, token });
  }

  setAvailable(available: boolean): void {
    this.current.update((state) => (state?.kind === 'mock' ? { ...state, available } : state));
  }

  close(): void {
    this.current.set(null);
  }
}
