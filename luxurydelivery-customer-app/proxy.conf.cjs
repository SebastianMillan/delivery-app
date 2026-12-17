const target = process.env.CUSTOMER_API_PROXY_TARGET || 'http://127.0.0.1:8080';

module.exports = {
  '/api/v1/**': { target },
  '/api/**': {
    target,
    pathRewrite: { '^/api': '' },
    cookiePathRewrite: { '/auth/session': '/api/auth/session' },
  },
};
