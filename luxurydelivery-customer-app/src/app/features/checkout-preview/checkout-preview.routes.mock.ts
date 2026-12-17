import { Routes } from '@angular/router';

export const checkoutPreviewRoutes: Routes = [
  {
    path: 'demo/compra',
    title: 'Compra de prueba · Luxury Delivery',
    loadComponent: () => import('./checkout-preview.page').then((page) => page.CheckoutPreviewPage),
  },
];
