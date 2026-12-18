declare const ADMIN_API_BASE_URL: string;
declare const ADMIN_KEYCLOAK_LOGIN: boolean;

export const appConfigValues = {
  apiBaseUrl: typeof ADMIN_API_BASE_URL === 'string' ? ADMIN_API_BASE_URL : 'http://localhost:8080',
  keycloakLogin: typeof ADMIN_KEYCLOAK_LOGIN === 'boolean' && ADMIN_KEYCLOAK_LOGIN,
} as const;
