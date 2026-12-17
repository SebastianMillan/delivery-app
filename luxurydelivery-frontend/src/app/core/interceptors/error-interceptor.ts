import { HttpContextToken, HttpErrorResponse, HttpInterceptorFn } from '@angular/common/http';
import { catchError, throwError } from 'rxjs';

export const PRESERVE_HTTP_ERROR = new HttpContextToken(() => false);

export const errorInterceptor: HttpInterceptorFn = (req, next) => {
  if (req.context.get(PRESERVE_HTTP_ERROR)) return next(req);

  return next(req).pipe(
    catchError((error: unknown) => {
      if (error instanceof HttpErrorResponse) {
        if (error.status === 0) {
          return throwError(() => new Error('No se pudo conectar con el backend.'));
        }

        const detail = error.error?.detail;
        const message = (typeof detail === 'string' && detail) ||
          (typeof error.error === 'string' && error.error) || error.message;
        return throwError(() => new Error(message || 'Error inesperado del servidor.'));
      }

      return throwError(() => new Error('Error inesperado.'));
    })
  );
};
