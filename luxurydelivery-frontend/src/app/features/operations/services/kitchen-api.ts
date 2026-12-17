import { HttpClient, HttpContext } from '@angular/common/http';
import { inject, Injectable } from '@angular/core';
import { map } from 'rxjs';
import { PRESERVE_HTTP_ERROR } from '../../../core/interceptors/error-interceptor';
import { API_V1_BASE_URL } from '../../../core/tokens/api-base-url.token';
import { ORDER_PHASES } from '../order-phases';

export type KitchenAction = 'ACCEPT' | 'REJECT' | 'MARK_READY';
export type KitchenCommand = { requestId: string; expectedVersion: number } & (
  { action: 'ACCEPT' | 'MARK_READY' } | { action: 'REJECT'; reason: string }
);

export interface KitchenOrder {
  view: 'KITCHEN';
  orderId: string;
  restaurantId: string;
  state: keyof typeof ORDER_PHASES;
  version: number;
  createdAt: string;
  acceptBy: string;
  availableActions: string[];
  lines: { productId: string; name: string; quantity: number }[];
}

export interface KitchenPage {
  items: KitchenOrder[];
  page: number;
  hasNext: boolean;
}

export interface KitchenSite {
  restaurantId: string;
  canWrite: boolean;
}

@Injectable({ providedIn: 'root' })
export class KitchenApi {
  private readonly http = inject(HttpClient);
  private readonly base = inject(API_V1_BASE_URL);
  private readonly orders = `${this.base}/orders`;
  private readonly options = { context: new HttpContext().set(PRESERVE_HTTP_ERROR, true) };

  sites() {
    return this.http.get<{
      memberships: { restaurantId: string; roles: string[]; permissions: string[] }[];
    }>(`${this.base}/me`, this.options).pipe(map(({ memberships }) => memberships.flatMap((membership) => {
      const { restaurantId, roles, permissions } = membership;
      const canWrite = permissions.includes('orders:kitchen');
      const canRead = roles.includes('RESTAURANT_ADMIN') && permissions.includes('orders:read');
      return canWrite || canRead ? [{ restaurantId, canWrite }] : [];
    })));
  }

  list(restaurantId: string, page: number) {
    return this.http.get<KitchenPage>(this.orders, {
      ...this.options, params: { view: 'KITCHEN', restaurantId, page, size: 20 },
    });
  }

  detail(orderId: string) {
    return this.http.get<KitchenOrder>(`${this.orders}/${orderId}`, {
      ...this.options, params: { view: 'KITCHEN' },
    });
  }

  act(orderId: string, command: KitchenCommand) {
    return this.http.post<KitchenOrder>(`${this.orders}/${orderId}/actions`, command, this.options);
  }
}
