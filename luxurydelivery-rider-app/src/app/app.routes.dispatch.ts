import { provideHttpClient } from '@angular/common/http';
import { inject } from '@angular/core';
import { Router, Routes } from '@angular/router';
import { DemoRiderSession, DISPATCH_TEST_ACCESS } from './core/auth/demo-rider-session';
import { DispatchApi } from './features/assignment/dispatch-api';

export const routes: Routes = [
  {
    path: '',
    providers: [provideHttpClient(), DispatchApi],
    children: [
      { path: '', pathMatch: 'full', redirectTo: 'invitacion' },
      {
        path: 'invitacion',
        title: 'Acceso local · Luxury Delivery Reparto',
        loadComponent: () =>
          import('./features/demo/demo-invitation/demo-invitation').then(
            (module) => module.DemoInvitation,
          ),
        canActivate: [
          () => !inject(DemoRiderSession).dispatch() || inject(Router).createUrlTree(['/turno']),
        ],
        providers: [
          {
            provide: DISPATCH_TEST_ACCESS,
            useFactory: () => {
              const api = inject(DispatchApi);
              return (token: string) => api.connect(token);
            },
          },
        ],
      },
      {
        path: 'turno',
        title: 'Turno y ofertas · Luxury Delivery Reparto',
        canActivate: [
          () =>
            !!inject(DemoRiderSession).dispatch() || inject(Router).createUrlTree(['/invitacion']),
        ],
        loadComponent: () =>
          import('./features/assignment/dispatch-offers').then((module) => module.DispatchOffers),
      },
      { path: '**', redirectTo: 'invitacion' },
    ],
  },
];
