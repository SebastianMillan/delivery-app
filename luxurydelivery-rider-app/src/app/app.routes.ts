import { inject } from '@angular/core';
import { Router, Routes } from '@angular/router';
import { AccessUnavailable } from './features/access/access-unavailable/access-unavailable';

export const routes: Routes = [
  { path: '', pathMatch: 'full', component: AccessUnavailable },
  { path: '**', redirectTo: () => inject(Router).createUrlTree(['/']) },
];
