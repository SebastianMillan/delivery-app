import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { inject, Injectable } from '@angular/core';
import type { components } from '../../../../../contracts/generated/api-v1';
import { API_BASE_URL } from '../../core/config/api-base-url';

type Schemas = components['schemas'];
export type AddressFixture = Schemas['AddressVerificationRequest']['fixture'];
export type AddressCandidate = NonNullable<
  Schemas['AddressVerificationProblem']['candidates']
>[number];
export type VerifiedAddress = Schemas['VerifiedAddress'];
export type Quote = Schemas['Quote'];
export type Checkout = Schemas['Checkout'];

export type CheckoutStart = {
  key: string;
  request: Schemas['CheckoutRequest'];
};

const timeout = 10000;

@Injectable()
export class CheckoutV1Api {
  private readonly http = inject(HttpClient);
  readonly url = `${inject(API_BASE_URL)}/v1`;

  me() {
    return this.http.get<Schemas['Me']>(`${this.url}/me`, { timeout });
  }

  verify(fixture: AddressFixture) {
    return this.http.post<VerifiedAddress>(`${this.url}/addresses`, { fixture }, { timeout });
  }

  quote(request: Schemas['QuoteRequest']) {
    return this.http.post<Quote>(`${this.url}/quotes`, request, { timeout });
  }

  start({ key, request }: CheckoutStart) {
    return this.http.post<Checkout>(`${this.url}/checkouts`, request, {
      headers: { 'Idempotency-Key': key },
      timeout,
    });
  }

  checkout(checkoutId: string) {
    return this.http.get<Checkout>(`${this.url}/checkouts/${encodeURIComponent(checkoutId)}`, {
      timeout,
    });
  }
}

export function checkoutProblem(
  error: unknown,
): Partial<Schemas['Problem']> & Pick<Schemas['AddressVerificationProblem'], 'candidates'> {
  return error instanceof HttpErrorResponse ? (error.error ?? {}) : {};
}
