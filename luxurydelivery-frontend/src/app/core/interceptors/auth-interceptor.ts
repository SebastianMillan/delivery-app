import { HttpErrorResponse, HttpInterceptorFn } from '@angular/common/http';
import { inject } from '@angular/core';
import { Router } from '@angular/router';
import { catchError, switchMap, throwError } from 'rxjs';
import { Auth } from '../services/auth';
import { API_BASE_URL } from '../tokens/api-base-url.token';

export const authInterceptor: HttpInterceptorFn = (request, next) => {
  const api = `${inject(API_BASE_URL).replace(/\/+$/, '')}/`;
  if (!request.url.startsWith(api) || request.headers.has('Authorization')) {
    return next(request);
  }

  const auth = inject(Auth);
  const router = inject(Router);
  const token = auth.getToken();
  const revision = auth.sessionRevision;
  if (!token) {
    return next(request);
  }

  return next(request.clone({ setHeaders: { Authorization: `Bearer ${token}` } })).pipe(
    catchError((error: unknown) => {
      if (!(error instanceof HttpErrorResponse) || error.status !== 401) {
        return throwError(() => error);
      }

      return auth.renew(token, revision).pipe(switchMap((renewedToken) => {
        if (renewedToken) {
          return next(request.clone({ setHeaders: { Authorization: `Bearer ${renewedToken}` } }));
        }
        if (!auth.profile()) {
          void router.navigate(['/login'], { queryParams: { returnUrl: router.url } });
        }
        return throwError(() => error);
      }));
    })
  );
};
