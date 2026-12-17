import { HttpClient } from '@angular/common/http';
import { inject, Injectable } from '@angular/core';
import { API_BASE_URL } from '../../core/config/api-base-url';

export interface CartItem {
  productId: number;
  name: string;
  quantity: number;
  unitPrice: number | null;
  subtotal: number | null;
  available: boolean;
}

export interface Cart {
  revision: string | null;
  restaurantId: number | null;
  restaurantName: string | null;
  postalCode: string | null;
  items: CartItem[];
  subtotal: number;
}

export const EMPTY_CART: Cart = {
  revision: null,
  restaurantId: null,
  restaurantName: null,
  postalCode: null,
  items: [],
  subtotal: 0,
};

@Injectable({ providedIn: 'root' })
export class CustomerCart {
  private readonly http = inject(HttpClient);
  private readonly url = `${inject(API_BASE_URL)}/cart`;

  get() {
    return this.http.get<Cart>(this.url);
  }

  add(restaurantId: number, productId: number) {
    return this.http.post<Cart>(`${this.url}/items`, { restaurantId, productId });
  }

  change(revision: string, productId: number, quantity: number) {
    return this.http.put<Cart>(`${this.url}/items/${productId}`, { revision, quantity });
  }

  clear(revision: string) {
    return this.http.delete<void>(this.url, { params: { revision } });
  }
}
