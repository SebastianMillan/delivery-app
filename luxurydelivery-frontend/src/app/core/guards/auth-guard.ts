import { inject } from '@angular/core';
import { CanActivateFn, CanMatchFn, Router } from '@angular/router';
import { map } from 'rxjs';
import { Auth } from '../services/auth';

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

export const guestGuard: CanActivateFn = () => {
  const router = inject(Router);
  return inject(Auth).restore().pipe(map((profile) => profile
    ? router.createUrlTree([profile.roles.includes('ADMIN') ? '/dashboard' : '/profile'])
    : true
  ));
};
