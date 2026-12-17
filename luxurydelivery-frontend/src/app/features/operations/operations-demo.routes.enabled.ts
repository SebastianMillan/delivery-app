import { isDevMode } from '@angular/core';
import { Routes } from '@angular/router';

const loadBoard = () =>
  import('./pages/operations-board/operations-board').then((module) => module.OperationsBoard);

export const operationsDemoRoutes: Routes = [
  {
    path: 'demo/operations',
    canMatch: [() => isDevMode()],
    children: [
      { path: '', pathMatch: 'full', redirectTo: 'kitchen' },
      {
        path: 'kitchen',
        data: { view: 'KITCHEN' },
        loadComponent: loadBoard,
        title: 'Cocina demo | Luxury Delivery',
      },
      {
        path: 'dispatch',
        data: { view: 'DISPATCH' },
        loadComponent: loadBoard,
        title: 'Despacho demo | Luxury Delivery',
      },
    ],
  },
];
