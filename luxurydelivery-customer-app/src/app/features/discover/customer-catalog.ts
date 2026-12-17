import { HttpClient } from '@angular/common/http';
import { inject, Injectable } from '@angular/core';
import { map, of, tap } from 'rxjs';
import { API_BASE_URL } from '../../core/config/api-base-url';
import { CustomerRestaurant } from './customer-restaurant';

export const POSTAL_CODE = /^[0-9]{5}$/;

@Injectable({ providedIn: 'root' })
export class CustomerCatalog {
  private readonly http = inject(HttpClient);
  private readonly apiBaseUrl = inject(API_BASE_URL);
  private lastCatalog?: { postalCode: string; restaurants: CustomerRestaurant[] };

  nearby(postalCode: string) {
    return this.http
      .get<CustomerRestaurant[]>(`${this.apiBaseUrl}/catalog/nearby`, {
        params: { postalCode },
        timeout: 10000,
      })
      .pipe(
        tap((restaurants) => {
          this.lastCatalog = { postalCode, restaurants };
        }),
      );
  }

  restaurant(postalCode: string, id: string) {
    const catalog = this.lastCatalog;
    const restaurants =
      catalog?.postalCode === postalCode ? of(catalog.restaurants) : this.nearby(postalCode);
    return restaurants.pipe(map((entries) => entries.find((entry) => String(entry.id) === id)));
  }
}
