import { Routes } from '@angular/router';
import { activeDemoShift, invitationWithoutShift } from './core/auth/demo-rider-guards';
import { DemoInvitation } from './features/demo/demo-invitation/demo-invitation';
import { DemoShift } from './features/demo/demo-shift/demo-shift';

export const routes: Routes = [
  { path: '', pathMatch: 'full', redirectTo: 'invitacion' },
  {
    path: 'invitacion',
    title: 'Invitación demo · Luxury Delivery Reparto',
    component: DemoInvitation,
    canActivate: [invitationWithoutShift],
  },
  {
    path: 'turno',
    title: 'Turno demo · Luxury Delivery Reparto',
    component: DemoShift,
    canActivate: [activeDemoShift],
  },
  { path: '**', redirectTo: 'invitacion' },
];
