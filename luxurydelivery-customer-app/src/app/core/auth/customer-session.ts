import { HttpBackend, HttpClient, HttpErrorResponse } from '@angular/common/http';
import { computed, inject, Injectable, signal } from '@angular/core';
import { Capacitor, CapacitorHttp } from '@capacitor/core';
import { catchError, defer, finalize, map, of, shareReplay, tap, throwError } from 'rxjs';
import { Observable } from 'rxjs';
import { API_BASE_URL } from '../config/api-base-url';

interface CustomerProfile {
  username: string;
  fullName: string;
  email: string | null;
  createdAt: string | null;
  roles: string[];
}

interface Session {
  accessToken: string;
  expiresAt: string;
  profile: CustomerProfile;
}

@Injectable({ providedIn: 'root' })
export class CustomerSession {
  private readonly http = new HttpClient(inject(HttpBackend));
  private readonly url = `${inject(API_BASE_URL)}/auth/session`;
  private readonly session = signal<Session | null>(null);
  private refreshRequest?: Observable<Session | null>;
  private restored = false;
  private revision = 0;

  readonly profile = computed(() => this.session()?.profile ?? null);

  get access() {
    return { token: this.session()?.accessToken, revision: this.revision };
  }

  restore() {
    const current = this.session();
    return this.restored && (!current || Date.parse(current.expiresAt) > Date.now())
      ? of(current?.profile ?? null)
      : this.refresh().pipe(map((session) => session?.profile ?? null));
  }

  login(username: string, password: string) {
    return this.request<Session>('customer/login', { username, password }).pipe(
      tap((session) => this.replace(session)),
    );
  }

  logout() {
    return this.request<void>('logout', null).pipe(tap(() => this.replace(null)));
  }

  renew(rejectedToken: string, revision: number) {
    if (revision !== this.revision) {
      return of(undefined);
    }
    const current = this.access.token;
    return current !== rejectedToken
      ? of(current)
      : this.refresh().pipe(
          map((session) => (revision === this.revision ? session?.accessToken : undefined)),
        );
  }

  private replace(session: Session | null) {
    this.revision++;
    this.restored = true;
    this.session.set(session);
  }

  private refresh(): Observable<Session | null> {
    if (!this.refreshRequest) {
      const revision = this.revision;
      const username = this.profile()?.username;
      this.refreshRequest = this.request<Session>('refresh', null).pipe(
        catchError((error: HttpErrorResponse) =>
          error.status === 401 ? of(null) : throwError(() => error),
        ),
        map((session) => {
          if (revision !== this.revision) {
            return this.session();
          }
          const current =
            session?.profile.roles.includes('CLIENT') &&
            (!username || session.profile.username === username)
              ? session
              : null;
          if (!current && username) {
            this.replace(null);
          } else {
            this.restored = true;
            this.session.set(current);
          }
          return current;
        }),
        finalize(() => (this.refreshRequest = undefined)),
        shareReplay(1),
      );
    }
    return this.refreshRequest;
  }

  private request<T>(path: string, body: object | null): Observable<T> {
    const url = `${this.url}/${path}`;
    const headers = { 'X-Session-Request': '1' };
    if (!Capacitor.isNativePlatform()) {
      return this.http.post<T>(url, body, { headers, withCredentials: true, timeout: 10000 });
    }

    // Let the native HTTP cookie jar handle the HttpOnly cookie outside the WebView.
    return defer(async () => {
      if (!url.startsWith('https://')) {
        throw new HttpErrorResponse({ status: 0, url });
      }
      const response = await CapacitorHttp.post({
        url,
        headers: { ...headers, 'Content-Type': 'application/json' },
        data: body ?? {},
        disableRedirects: true,
        connectTimeout: 10000,
        readTimeout: 10000,
      });
      if (response.status < 200 || response.status >= 300) {
        throw new HttpErrorResponse({ status: response.status, error: response.data, url });
      }
      return response.data as T;
    });
  }
}
