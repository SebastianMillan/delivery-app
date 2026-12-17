declare const ADMIN_API_BASE_URL: string;

export const appConfigValues = {
  apiBaseUrl: typeof ADMIN_API_BASE_URL === 'string' ? ADMIN_API_BASE_URL : 'http://localhost:8080',
} as const;
