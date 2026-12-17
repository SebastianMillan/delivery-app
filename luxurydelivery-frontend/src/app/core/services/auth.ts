import { HttpBackend, HttpClient } from '@angular/common/http';
import { computed, inject, Injectable, signal } from '@angular/core';
import { catchError, finalize, map, Observable, of, shareReplay, tap } from 'rxjs';
import { BrowserSession, UserProfile } from '../models/user';
import { API_BASE_URL } from '../tokens/api-base-url.token';

@Injectable({ providedIn: 'root' })
export class Auth {
  private readonly http = new HttpClient(inject(HttpBackend));
  private readonly url = `${inject(API_BASE_URL).replace(/\/+$/, '')}/auth/session`;
  private readonly options = { withCredentials: true, headers: { 'X-Session-Request': '1' } };
  private readonly session = signal<BrowserSession | null>(null);
  private refreshRequest?: Observable<BrowserSession | null>;
  private restored = false;
  private revision = 0;

  readonly profile = computed(() => this.session()?.profile ?? null);

  constructor() {
    try {
      localStorage.removeItem('luxury_delivery_token');
    } catch {
      // Some browser privacy settings disable storage; the current session does not use it.
    }
  }

  getToken(): string | null {
    return this.session()?.accessToken ?? null;
  }

  get sessionRevision(): number {
    return this.revision;
  }

  restore(): Observable<UserProfile | null> {
    const current = this.session();
    return this.restored && (!current || Date.parse(current.expiresAt) > Date.now())
      ? of(current?.profile ?? null)
      : this.refresh().pipe(map((session) => session?.profile ?? null));
  }

  login(username: string, password: string): Observable<UserProfile> {
    return this.http.post<BrowserSession>(`${this.url}/login`, { username, password }, this.options).pipe(
      tap((session) => {
        this.revision++;
        this.restored = true;
        this.session.set(session);
      }),
      map((session) => session.profile)
    );
  }

  logout(): Observable<void> {
    return this.http.post<void>(`${this.url}/logout`, null, this.options).pipe(
      tap(() => {
        this.revision++;
        this.restored = true;
        this.session.set(null);
      })
    );
  }

  renew(rejectedToken: string, revision: number): Observable<string | null> {
    if (revision !== this.revision) {
      return of(null);
    }
    const currentToken = this.getToken();
    return currentToken !== rejectedToken
      ? of(currentToken)
      : this.refresh().pipe(map((session) => revision === this.revision ? session?.accessToken ?? null : null));
  }

  private refresh(): Observable<BrowserSession | null> {
    if (!this.refreshRequest) {
      const revision = this.revision;
      const username = this.profile()?.username;
      this.refreshRequest = this.http.post<BrowserSession>(`${this.url}/refresh`, null, this.options).pipe(
        catchError(() => of(null)),
        map((session) => {
          if (revision !== this.revision) {
            return this.session();
          }
          const current = username && session?.profile.username !== username ? null : session;
          this.restored = true;
          this.session.set(current);
          return current;
        }),
        finalize(() => this.refreshRequest = undefined),
        shareReplay(1)
      );
    }
    return this.refreshRequest;
  }
}
