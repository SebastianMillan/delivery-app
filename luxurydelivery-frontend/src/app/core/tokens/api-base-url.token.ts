import { inject, InjectionToken } from '@angular/core';

export const API_BASE_URL = new InjectionToken<string>('API_BASE_URL');

export const API_V1_BASE_URL = new InjectionToken<string>('API_V1_BASE_URL', {
  factory: () => {
    const base = inject(API_BASE_URL).replace(/\/+$/, '');
    return base === '/api' ? '/api/v1' : `${base}/api/v1`;
  },
});
