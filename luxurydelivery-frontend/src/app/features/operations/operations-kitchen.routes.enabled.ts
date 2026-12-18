import { isDevMode } from '@angular/core';
import { Routes } from '@angular/router';
import { authGuard } from '../../core/guards/auth-guard';

export const operationsKitchenRoutes: Routes = [
  {
    path: 'operations/kitchen',
    canMatch: [() => isDevMode()],
    canActivate: [authGuard],
    loadComponent: () => import('./pages/kitchen-board/kitchen-board').then((module) => module.KitchenBoard),
    title: 'Cocina | Luxury Delivery',
  },
  {
    path: 'operations/dispatch',
    canMatch: [() => isDevMode()],
    canActivate: [authGuard],
    loadComponent: () => import('./pages/dispatch-board/dispatch-board').then((module) => module.DispatchBoard),
    title: 'Despacho | Luxury Delivery',
  },
];
