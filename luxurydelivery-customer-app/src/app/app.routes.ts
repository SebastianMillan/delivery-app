import { Routes } from '@angular/router';
import { customerGuard } from './core/auth/customer-auth';
import { checkoutPreviewRoutes } from './features/checkout-preview/checkout-preview.routes';
import {
  checkoutV1Route,
  orderChatRoute,
  orderNoticesRoute,
} from './features/checkout-v1/checkout-v1.route';
import { DiscoverPage } from './features/discover/discover/discover.page';

export const routes: Routes = [
  { path: '', pathMatch: 'full', component: DiscoverPage, title: 'Explorar · Luxury Delivery' },
  {
    path: 'restaurantes/:id',
    title: 'Carta · Luxury Delivery',
    loadComponent: () =>
      import('./features/discover/restaurant/restaurant.page').then((page) => page.RestaurantPage),
  },
  {
    path: 'login',
    title: 'Iniciar sesión · Luxury Delivery',
    loadComponent: () => import('./features/auth/login.page').then((page) => page.LoginPage),
  },
  {
    path: 'carrito',
    title: 'Carrito · Luxury Delivery',
    canActivate: [customerGuard],
    loadComponent: () => import('./features/cart/cart.page').then((page) => page.CartPage),
  },
  {
    path: 'perfil',
    title: 'Mi perfil · Luxury Delivery',
    canActivate: [customerGuard],
    data: { orderNoticesPath: orderNoticesRoute?.path },
    loadComponent: () => import('./features/orders/orders.page').then((page) => page.OrdersPage),
  },
  { path: 'pedidos', pathMatch: 'full', redirectTo: 'perfil' },
  {
    path: 'pedidos/:id',
    title: 'Detalle del pedido · Luxury Delivery',
    canActivate: [customerGuard],
    data: { deliveryPin: checkoutV1Route !== null, assignmentChat: orderChatRoute !== null },
    loadComponent: () => import('./features/orders/orders.page').then((page) => page.OrdersPage),
  },
  ...checkoutPreviewRoutes,
  ...(checkoutV1Route ? [checkoutV1Route] : []),
  ...(orderNoticesRoute ? [orderNoticesRoute] : []),
  ...(orderChatRoute ? [orderChatRoute] : []),
  { path: '**', redirectTo: '' },
];
