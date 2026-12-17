import { HttpClient, HttpContext } from '@angular/common/http';
import { inject, Injectable } from '@angular/core';
import { PRESERVE_HTTP_ERROR } from '../../../core/interceptors/error-interceptor';
import { API_V1_BASE_URL } from '../../../core/tokens/api-base-url.token';

export const DAYS = [
  ['MONDAY', 'Lunes'], ['TUESDAY', 'Martes'], ['WEDNESDAY', 'Miércoles'], ['THURSDAY', 'Jueves'],
  ['FRIDAY', 'Viernes'], ['SATURDAY', 'Sábado'], ['SUNDAY', 'Domingo'],
] as const;

export interface Opening {
  day: (typeof DAYS)[number][0];
  opensAt: string;
  closesAt: string;
}

export interface Closure {
  startsAt: string;
  endsAt: string;
}

export interface DeliveryPolicy {
  timeZone: string;
  paused: boolean;
  openings: Opening[];
  closures: Closure[];
}

export interface PolicySnapshot {
  restaurantId: string;
  revision: string;
  policy: DeliveryPolicy | null;
}

@Injectable({ providedIn: 'root' })
export class PolicyApi {
  private readonly http = inject(HttpClient);
  private readonly url = `${inject(API_V1_BASE_URL)}/coverage/restaurants`;
  private readonly options = { context: new HttpContext().set(PRESERVE_HTTP_ERROR, true) };

  read(restaurantId: string) {
    return this.http.get<PolicySnapshot>(`${this.url}/${restaurantId}/policy`, this.options);
  }

  replace(restaurantId: string, expectedRevision: string, policy: DeliveryPolicy) {
    return this.http.put<PolicySnapshot>(
      `${this.url}/${restaurantId}/policy`, { expectedRevision, policy }, this.options,
    );
  }
}
