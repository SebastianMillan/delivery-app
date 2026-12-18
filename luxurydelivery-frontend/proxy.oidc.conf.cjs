const target = process.env.PANEL_API_PROXY_TARGET || 'http://127.0.0.1:8080';
const callback = '/api/login/oauth2/code/keycloak';

module.exports = {
  [`^${callback}(?:\\?|$)`]: {
    target,
    cookiePathRewrite: { '/auth/session': '/api/auth/session' },
    configure(proxy) {
      proxy.on('error', (_error, request, response) => {
        // Vite logs request.url on proxy errors; the callback query contains the authorization code.
        request.url = callback;
        if (!response.headersSent) {
          response.writeHead(303, {
            Location: '/login?oidc=failed',
            'Cache-Control': 'no-store',
            'Referrer-Policy': 'no-referrer',
          }).end();
        }
      });
    },
  },
  '/api/v1/**': { target },
  '/api/**': {
    target,
    pathRewrite: { '^/api': '' },
    cookiePathRewrite: { '/auth/session': '/api/auth/session' },
  },
};
