import { inject } from '@angular/core';
import { CanActivateFn, CanMatchFn, Router } from '@angular/router';
import { map, of, switchMap } from 'rxjs';
import { Auth } from '../services/auth';
import { CatalogAccess } from '../services/catalog-access';

export const authGuard: CanActivateFn = (_route, state) => {
  const router = inject(Router);
  return inject(Auth).restore().pipe(map((profile) => profile
    ? true
    : router.createUrlTree(['/login'], { queryParams: { returnUrl: state.url } })
  ));
};

export const adminGuard: CanActivateFn = (_route, state) => {
  const router = inject(Router);
  return inject(Auth).restore().pipe(map((profile) => {
    if (!profile) {
      return router.createUrlTree(['/login'], { queryParams: { returnUrl: state.url } });
    }
    return profile.roles.includes('ADMIN') ? true : router.createUrlTree(['/profile']);
  }));
};

export const adminLayoutMatch: CanMatchFn = () => inject(Auth).restore().pipe(
  map((profile) => profile?.roles.includes('ADMIN') ?? false)
);

export const catalogGuard: CanActivateFn = (_route, state) => {
  const router = inject(Router);
  const access = inject(CatalogAccess);
  return inject(Auth).restore().pipe(switchMap((profile) => {
    if (!profile) {
      return of(router.createUrlTree(['/login'], { queryParams: { returnUrl: state.url } }));
    }
    return access.restaurantIds(true).pipe(map((ids) => ids.length > 0
      ? true
      : router.createUrlTree([profile.roles.includes('ADMIN') ? '/dashboard' : '/profile'])));
  }));
};

export const guestGuard: CanActivateFn = () => {
  const router = inject(Router);
  return inject(Auth).restore().pipe(map((profile) => profile
    ? router.createUrlTree([profile.roles.includes('ADMIN') ? '/dashboard' : '/carta'])
    : true
  ));
};
