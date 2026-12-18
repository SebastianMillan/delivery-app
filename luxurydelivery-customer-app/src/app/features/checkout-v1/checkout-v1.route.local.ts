import type { Route } from '@angular/router';
import { customerGuard } from '../../core/auth/customer-auth';

export const checkoutV1Route: Route = {
  path: 'carrito/compra-v1',
  title: 'Compra local v1 · Luxury Delivery',
  canActivate: [customerGuard],
  loadComponent: () => import('./checkout-v1.page').then((page) => page.CheckoutV1Page),
};

export const orderNoticesRoute: Route = {
  path: 'avisos',
  title: 'Avisos de pedidos · Luxury Delivery',
  canActivate: [customerGuard],
  loadComponent: () => import('../orders/order-notices.page').then((page) => page.OrderNoticesPage),
};
