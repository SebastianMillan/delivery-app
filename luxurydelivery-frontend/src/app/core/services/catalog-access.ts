import { HttpClient } from '@angular/common/http';
import { inject, Injectable } from '@angular/core';
import { catchError, map, Observable, of, shareReplay } from 'rxjs';
import { API_V1_BASE_URL } from '../tokens/api-base-url.token';
import { Auth } from './auth';

interface Me {
  memberships: { restaurantId: string; permissions: string[] }[];
}

@Injectable({ providedIn: 'root' })
export class CatalogAccess {
  private readonly auth = inject(Auth);
  private readonly http = inject(HttpClient);
  private readonly url = `${inject(API_V1_BASE_URL)}/me`;
  private request?: { revision: number; restaurantIds: Observable<string[]> };

  restaurantIds(refresh = false): Observable<string[]> {
    const revision = this.auth.sessionRevision;
    if (refresh || this.request?.revision !== revision) {
      const restaurantIds = this.http.get<Me>(this.url).pipe(
        map(({ memberships }) => [...new Set(memberships
          .filter(({ permissions }) => permissions.includes('catalog:admin'))
          .map(({ restaurantId }) => restaurantId))]),
        shareReplay(1),
      );
      this.request = { revision, restaurantIds };
    }

    return this.request.restaurantIds.pipe(catchError(() => of([])));
  }
}
