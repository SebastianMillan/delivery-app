import { Injectable, signal } from '@angular/core';

const invitations = new Map([
  ['DEMO-ALBA', { name: 'Alba Demo', enabled: true }],
  ['DEMO-MATEO', { name: 'Mateo Demo', enabled: true }],
  ['DEMO-BAJA', { name: 'Rider inactivo', enabled: false }],
]);

interface DemoShiftState {
  readonly riderName: string;
  readonly available: boolean;
}

@Injectable({ providedIn: 'root' })
export class DemoRiderSession {
  // shortcut: el turno vive solo en memoria; AUTH-02 integrará la sesión móvil real.
  private readonly currentShift = signal<DemoShiftState | null>(null);
  readonly shift = this.currentShift.asReadonly();

  activate(code: string): boolean {
    const invitation = invitations.get(code.trim());
    if (this.currentShift() || !invitation?.enabled) {
      return false;
    }

    this.currentShift.set({ riderName: invitation.name, available: false });
    return true;
  }

  setAvailable(available: boolean): void {
    this.currentShift.update((shift) => (shift ? { ...shift, available } : null));
  }

  close(): void {
    this.currentShift.set(null);
  }
}
