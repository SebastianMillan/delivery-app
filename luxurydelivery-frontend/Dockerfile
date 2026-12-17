FROM node:24.22.1-bookworm-slim@sha256:be8204d4bd327363357f532187b752ff62759c31bedf98e9e18fc08c9cbd605c AS build
WORKDIR /workspace
COPY package.json package-lock.json ./
RUN --mount=type=cache,target=/root/.npm npm install --global npm@12.2.1 && npm ci
COPY . .
RUN npm run build -- --define 'ADMIN_API_BASE_URL="/api"'

FROM nginxinc/nginx-unprivileged:1.30-alpine@sha256:f5116ed4606f3eb015dd4a8e28cb9b351476dc0ad4bc6e9f93b19cec130cdf03
ENV WEB_PUBLIC_SCHEME=http \
    NGINX_ENVSUBST_FILTER=^WEB_PUBLIC_SCHEME$
COPY nginx.conf.template /etc/nginx/templates/default.conf.template
COPY --from=build /workspace/dist/luxurydelivery-frontend/browser/ /usr/share/nginx/html/
EXPOSE 8080
HEALTHCHECK --interval=10s --timeout=4s --retries=3 \
  CMD wget -q -O /dev/null http://127.0.0.1:8080/healthz
