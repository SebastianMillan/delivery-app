import { HttpErrorResponse, HttpInterceptorFn } from '@angular/common/http';
import { inject } from '@angular/core';
import { CanActivateFn, Router } from '@angular/router';
import { catchError, map, of, switchMap, throwError } from 'rxjs';
import { API_BASE_URL } from '../config/api-base-url';
import { CustomerSession } from './customer-session';

export const customerGuard: CanActivateFn = (_route, state) => {
  const session = inject(CustomerSession);
  const router = inject(Router);
  const login = router.createUrlTree(['/login'], { queryParams: { returnUrl: state.url } });
  return session.restore().pipe(
    map((profile) => (profile ? true : login)),
    catchError(() => of(login)),
  );
};

export const customerAuthInterceptor: HttpInterceptorFn = (request, next) => {
  const api = `${inject(API_BASE_URL)}/`;
  const path = request.url.slice(api.length);
  const assignmentChat = /^v1\/(?:orders\/[1-9]\d*\/chat-assignment|assignments\/[^/]+\/messages)$/;
  const protectedPath =
    /^(?:cart|orders)(?:\/|$)|^v1\/(?:me|addresses|quotes|checkouts(?:\/[^/]+)?|orders\/[1-9]\d*\/delivery-pin|notifications)$/;
  if (!request.url.startsWith(api) || !(protectedPath.test(path) || assignmentChat.test(path))) {
    return next(request);
  }

  const session = inject(CustomerSession);
  const router = inject(Router);
  const { token, revision } = session.access;
  if (!token) {
    return next(request);
  }
  const authenticate = (accessToken: string) =>
    request.clone({ setHeaders: { Authorization: `Bearer ${accessToken}` } });
  return next(authenticate(token)).pipe(
    catchError((error: unknown) => {
      if (!(error instanceof HttpErrorResponse) || error.status !== 401) {
        return throwError(() => error);
      }
      return session.renew(token, revision).pipe(
        switchMap((renewedToken) => {
          if (renewedToken) {
            return next(authenticate(renewedToken));
          }
          if (!session.profile()) {
            void router.navigate(['/login'], {
              queryParams: {
                returnUrl: router.url,
                sessionExpired:
                  path === 'v1/notifications' || assignmentChat.test(path) ? '1' : undefined,
              },
            });
          }
          return throwError(() => error);
        }),
      );
    }),
  );
};
