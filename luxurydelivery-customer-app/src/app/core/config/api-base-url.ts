import { InjectionToken } from '@angular/core';

declare const CUSTOMER_API_BASE_URL: string;

export const API_BASE_URL = new InjectionToken<string>('API_BASE_URL', {
  factory: () =>
    typeof CUSTOMER_API_BASE_URL === 'string' ? CUSTOMER_API_BASE_URL.replace(/\/+$/, '') : '/api',
});
