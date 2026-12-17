import { HttpClient, HttpContext } from '@angular/common/http';
import { inject, Injectable } from '@angular/core';
import { map } from 'rxjs';
import { PRESERVE_HTTP_ERROR } from '../../core/interceptors/error-interceptor';
import { API_BASE_URL, API_V1_BASE_URL } from '../../core/tokens/api-base-url.token';

export type PublicationStatus = 'DRAFT' | 'PUBLISHED' | 'PAUSED' | 'SOLD_OUT';

export interface CatalogProduct {
  productId: string;
  name: string | null;
  categoryId: string;
  active: boolean;
  status: PublicationStatus;
  allergens: string[];
}

export interface CatalogPageResult {
  items: CatalogProduct[];
  page: number;
  size: number;
  hasNext: boolean;
}

export interface CreateDish {
  name: string;
  description: string | null;
  priceMinorUnits: number;
  categoryId: string;
  allergenIds: string[];
  portion: 'TAPA' | 'HALF' | 'FULL' | 'FAMILY';
}

export interface CatalogOption {
  id: string;
  name: string;
}

export interface CatalogSite {
  name: string;
  active: boolean;
  categories: CatalogOption[];
}

interface LegacyOption {
  id: number;
  name: string;
}

@Injectable({ providedIn: 'root' })
export class CatalogApi {
  private readonly http = inject(HttpClient);
  private readonly base = inject(API_BASE_URL).replace(/\/+$/, '');
  private readonly catalog = `${inject(API_V1_BASE_URL)}/catalog/restaurants`;
  private readonly options = { context: new HttpContext().set(PRESERVE_HTTP_ERROR, true) };

  products(restaurantId: string, search: string, page: number) {
    return this.http.get<CatalogPageResult>(`${this.catalog}/${restaurantId}/products`, {
      ...this.options,
      params: { page, size: 20, ...(search ? { search } : {}) },
    });
  }

  createDish(restaurantId: string, dish: CreateDish) {
    return this.http.post<CatalogProduct>(`${this.catalog}/${restaurantId}/dishes`, dish, this.options);
  }

  publish(restaurantId: string, productId: string, status: PublicationStatus) {
    return this.http.put<CatalogProduct>(
      `${this.catalog}/${restaurantId}/products/${productId}/publication`, { status }, this.options,
    );
  }

  site(restaurantId: string) {
    return this.http.get<{
      name: string;
      active: boolean;
      categoryDTOList: (LegacyOption & { activate: boolean })[];
    }>(`${this.base}/restaurant/${restaurantId}`, this.options).pipe(
      map(({ name, active, categoryDTOList }): CatalogSite => ({
        name,
        active,
        categories: this.optionsFrom(categoryDTOList.filter((category) => category.activate)),
      })),
    );
  }

  allergens() {
    return this.http.get<(LegacyOption & { active: boolean })[] | null>(
      `${this.base}/allergen`, this.options,
    ).pipe(map((items) => this.optionsFrom((items ?? []).filter((item) => item.active))));
  }

  private optionsFrom(items: LegacyOption[]): CatalogOption[] {
    // The legacy APIs send numeric IDs; reject IDs that cannot be represented exactly.
    if (items.some(({ id }) => !Number.isSafeInteger(id) || id < 1)) {
      throw new Error('Las referencias del catálogo no se pueden leer con seguridad.');
    }
    return items.map(({ id, name }) => ({ id: String(id), name }));
  }
}
