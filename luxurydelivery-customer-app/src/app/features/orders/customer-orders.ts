import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { inject, Injectable } from '@angular/core';
import type { components } from '../../../../../contracts/generated/api-v1';
import { API_BASE_URL } from '../../core/config/api-base-url';

export interface DeliveryAddress {
  street: string;
  city: string;
  postalCode: string;
  instructions: string;
}

export interface OrderCart {
  restaurantId: number;
  items: { productId: number; quantity: number }[];
  deliveryAddress: DeliveryAddress;
}

export interface OrderQuote {
  quoteKey: string;
  items: { productId: number; name: string; quantity: number; subtotal: number }[];
  subtotal: number;
  deliveryFee: number;
  total: number;
  currency: string;
  estimatedFrom: string;
  estimatedUntil: string;
}

type OrderState = components['schemas']['OrderState'];

export interface OrderSummary {
  id: number;
  stateOrder: OrderState;
  dateTime: string;
  restaurantName: string | null;
  total: number;
  currency: string;
  estimatedUntil: string | null;
  incidentOpen: boolean;
}

export interface OrderDetails extends OrderSummary {
  deliveryAddress: DeliveryAddress | null;
  estimatedFrom: string | null;
  paymentStatus:
    'NOT_TRACKED' | 'AUTHORIZED' | 'CAPTURED' | 'RELEASED' | 'REFUND_PENDING' | 'REFUNDED';
  orderlineDTOList: { id: number; product: string; quantity: number; subtotal: number }[];
}

interface OrdersPageResponse {
  content: OrderSummary[];
  page: { number: number; totalPages: number };
}

export const ORDER_STATE_LABEL: Record<OrderState, string> = {
  PENDING: 'Pendiente de confirmación',
  IN_KITCHEN: 'En preparación',
  READY: 'Listo para recoger',
  ON_DELIVERY: 'En reparto',
  DELIVERED: 'Entregado',
  CANCELLED: 'Cancelado',
  NOT_DELIVERED: 'No entregado',
};

export function isOrderInProgress(state: OrderState): boolean {
  return (
    state === 'PENDING' || state === 'IN_KITCHEN' || state === 'READY' || state === 'ON_DELIVERY'
  );
}

export function orderError(error: unknown, fallback: string): string {
  if (error instanceof HttpErrorResponse && typeof error.error?.code === 'string') {
    const code = error.error.code as string;
    if (/^(order|cart)\./.test(code) && typeof error.error.detail === 'string') {
      return error.error.detail;
    }
  }
  return fallback;
}

@Injectable({ providedIn: 'root' })
export class CustomerOrders {
  private readonly http = inject(HttpClient);
  private readonly base = inject(API_BASE_URL);
  private readonly url = `${this.base}/orders`;

  quote(cart: OrderCart) {
    return this.http.post<OrderQuote>(`${this.url}/quote`, cart);
  }

  checkout(request: { requestId: string; quoteKey: string; cart: OrderCart }) {
    return this.http.post<OrderDetails>(`${this.url}/from-cart`, request, { timeout: 15000 });
  }

  list(page: number) {
    return this.http.get<OrdersPageResponse>(this.url, { params: { page } });
  }

  current() {
    return this.http.get<OrderSummary | null>(`${this.url}/current`, { timeout: 10000 });
  }

  detail(id: string) {
    return this.http.get<OrderDetails>(`${this.url}/${id}`);
  }

  notices(page: number) {
    return this.http.get<components['schemas']['OrderNoticePage']>(`${this.base}/v1/notifications`, {
      params: { page },
      cache: 'no-store',
      timeout: 10000,
    });
  }

  deliveryPin(id: string) {
    return this.http.get<components['schemas']['DeliveryPin']>(
      `${this.base}/v1/orders/${encodeURIComponent(id)}/delivery-pin`,
      { cache: 'no-store', timeout: 10000 },
    );
  }
}
