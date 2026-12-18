import { HttpClient, HttpContext } from '@angular/common/http';
import { inject, Injectable } from '@angular/core';
import { map } from 'rxjs';
import type { components } from '../../../../../../contracts/generated/api-v1';
import { PRESERVE_HTTP_ERROR } from '../../../core/interceptors/error-interceptor';
import { API_V1_BASE_URL } from '../../../core/tokens/api-base-url.token';

type Schemas = components['schemas'];
export type DispatchOrder = Schemas['DispatchOrder'];
export type DispatchOffer = Schemas['Offer'];
export type CreateOffer = Schemas['CreateOfferRequest'];

@Injectable({ providedIn: 'root' })
export class DispatchApi {
  private readonly http = inject(HttpClient);
  private readonly base = inject(API_V1_BASE_URL);
  private readonly orders = `${this.base}/orders`;
  private readonly options = { context: new HttpContext().set(PRESERVE_HTTP_ERROR, true) };

  sites() {
    return this.http.get<Schemas['Me']>(`${this.base}/me`, this.options).pipe(
      map(({ memberships }) => memberships.flatMap(({ restaurantId, roles, permissions }) => {
        const canWrite = permissions.includes('dispatch:write');
        const canRead = roles.includes('RESTAURANT_ADMIN') && permissions.includes('orders:read');
        return canWrite || canRead ? [{ restaurantId, canWrite }] : [];
      })),
    );
  }

  list(restaurantId: string, page: number) {
    return this.http.get<Schemas['OrderPage']>(this.orders, {
      ...this.options, params: { view: 'DISPATCH', restaurantId, page },
    }).pipe(map((result) => ({
      ...result,
      items: result.items.filter((order): order is DispatchOrder =>
        order.view === 'DISPATCH' && order.restaurantId === restaurantId),
    })));
  }

  detail(restaurantId: string, orderId: string) {
    return this.http.get<Schemas['Order']>(`${this.orders}/${orderId}`, {
      ...this.options, params: { view: 'DISPATCH' },
    }).pipe(map((order) => {
      if (order.view !== 'DISPATCH' || order.restaurantId !== restaurantId || order.orderId !== orderId) {
        throw new Error('El pedido no está disponible en esta sede.');
      }
      return order;
    }));
  }

  eligibleRiders(restaurantId: string, page: number) {
    return this.http.get<Schemas['EligibleRiderPage']>(
      `${this.base}/dispatch/restaurants/${restaurantId}/eligible-riders`,
      { ...this.options, params: { page } },
    );
  }

  offers(restaurantId: string, orderId: string, page: number) {
    return this.http.get<Schemas['OfferPage']>(`${this.orders}/${orderId}/offers`, {
      ...this.options, params: { page },
    }).pipe(map((result) => ({
      ...result, items: result.items.filter((offer) => offer.restaurantId === restaurantId && offer.orderId === orderId),
    })));
  }

  createOffer(orderId: string, command: CreateOffer) {
    return this.http.post<DispatchOffer>(`${this.orders}/${orderId}/offers`, command, {
      ...this.options, timeout: 15_000,
    });
  }
}
