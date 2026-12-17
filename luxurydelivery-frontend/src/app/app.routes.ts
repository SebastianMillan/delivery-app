import { Routes } from '@angular/router';
import { Login } from './features/auth/login/login';
import { AdminShell } from './features/admin/components/admin-shell/admin-shell';
import { AdminDashboardPage } from './features/admin/pages/admin-dashboard-page/admin-dashboard-page';
import { AdminEntityPage } from './features/admin/pages/admin-entity-page/admin-entity-page';
import { adminGuard, adminLayoutMatch, authGuard, catalogGuard, guestGuard } from './core/guards/auth-guard';
import { ProfilePage } from './features/auth/profile/profile';
import { operationsDemoRoutes } from './features/operations/operations-demo.routes';
import { operationsKitchenRoutes } from './features/operations/operations-kitchen.routes';
import type { CatalogPage } from './features/catalog/pages/catalog-page';

export const routes: Routes = [
  { path: 'login', component: Login, canActivate: [guestGuard], title: 'Acceso | Luxury Delivery' },
  ...operationsDemoRoutes,
  ...operationsKitchenRoutes,
  {
    path: 'carta',
    component: AdminShell,
    canActivate: [catalogGuard],
    children: [
      {
        path: '',
        loadComponent: () => import('./features/catalog/pages/catalog-page').then((module) => module.CatalogPage),
        canDeactivate: [(page: CatalogPage) => page.canLeavePolicy()],
        title: 'Carta por sede | Luxury Delivery'
      }
    ]
  },
  {
    path: '',
    component: AdminShell,
    canActivateChild: [adminGuard],
    children: [
      { path: 'dashboard', component: AdminDashboardPage, title: 'Vista general | Luxury Delivery' },
      { path: 'management/:entityKey', component: AdminEntityPage, title: 'Catálogo | Luxury Delivery' },
      {
        path: 'profile',
        component: ProfilePage,
        canMatch: [adminLayoutMatch],
        data: { adminLayout: true },
        title: 'Mi perfil | Luxury Delivery'
      },
      { path: 'products', redirectTo: 'management/product', pathMatch: 'full' },
      { path: '', redirectTo: 'dashboard', pathMatch: 'full' }
    ]
  },
  { path: 'profile', component: ProfilePage, canActivate: [authGuard], title: 'Mi perfil | Luxury Delivery' },
  { path: '**', redirectTo: 'dashboard' }
];
