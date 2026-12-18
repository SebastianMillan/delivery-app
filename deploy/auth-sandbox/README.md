# Sandbox local de Keycloak (AUTH-02)

Este ensayo arranca solo el proveedor OIDC en `127.0.0.1:8180`. Usa un realm de prueba y una cuenta sintética con credenciales generadas. Keycloak usa su base de desarrollo dentro del contenedor desechable, sin cargar los datos de Luxury Delivery. El HTTP de este ensayo se limita a loopback.

## Arrancar y comprobar

Desde la raíz, con Docker Compose, OpenSSL, Node/npm y Chromium de Playwright:

```bash
export AUTH_SANDBOX_ADMIN_PASSWORD="$(openssl rand -hex 32)"
export AUTH_SANDBOX_WEB_SECRET="$(openssl rand -hex 32)"
export AUTH_SANDBOX_USER_PASSWORD="$(openssl rand -hex 32)"

auth_sandbox() {
  docker compose -f deploy/auth-sandbox/compose.yaml --profile auth-sandbox "$@"
}
auth_sandbox up -d --wait --wait-timeout 120

curl -fsS http://localhost:8180/realms/delivery-sandbox/.well-known/openid-configuration
npm --prefix qa ci
# Si Chromium aún no está instalado: (cd qa && npx playwright install chromium)
node --test qa/auth-provider.test.mjs

auth_sandbox down
unset AUTH_SANDBOX_ADMIN_PASSWORD AUTH_SANDBOX_WEB_SECRET AUTH_SANDBOX_USER_PASSWORD
```

Repite `down` y `up` si regeneras los secretos o cambias la fixture: Keycloak no sobreescribe un realm existente al reiniciar. El administrador local `sandbox-bootstrap` es independiente de `sandbox.user`, que es la cuenta que utiliza Playwright. No imprimas la salida de `docker compose config` con los secretos resueltos.

## Clientes y alcance de la prueba

| Cliente | Tipo | Único redirect local |
| --- | --- | --- |
| `delivery-web` | Confidencial; secreto local, autenticación Basic en el token endpoint | `http://localhost:8280/api/login/oauth2/code/keycloak` |
| `delivery-customer` | Público; sin secreto | `http://localhost:8280/mobile/customer/oidc` |
| `delivery-rider` | Público; sin secreto | `http://localhost:8280/mobile/rider/oidc` |

Los tres usan Authorization Code con PKCE `S256`. Los clientes móviles reciben tokens de acceso con audiencia de prueba `delivery-api-sandbox`, separada del destinatario de sus ID tokens. El realm no configura Google, autoalta ni mapeadores de roles externos. `sandbox.user` no tiene permisos de staff ni de rider: una identidad autenticada identifica a la persona por `(iss, sub)`; sus permisos y sedes se resuelven en Luxury Delivery según AUTH-01.

El guion pasa por el formulario real de Keycloak y comprueba la redirección que devuelve el proveedor antes de que Chromium la siga; no arranca ningún servidor en `8280`. Comprueba discovery y firma, el canje positivo de los tres clientes, el rechazo de redirects ajenos o de otra app, el secreto obligatorio para web y el rechazo de PKCE ausente, `plain` o con verificador incorrecto en móviles. Comprueba también audiencia de acceso, ausencia de claims de roles y rotación de refresh tokens con rechazo del token anterior.

Para continuar el callback hasta el backend, usa el [perfil local `web-oidc`](../../luxurydelivery/auth-02.md#sesión-web-con-keycloak-local) o la [variante local del panel](../../luxurydelivery/auth-02.md#acceso-desde-el-panel-local).

## Qué queda pendiente

- **Google → Keycloak:** registrar el callback HTTPS real del broker cuando haya DNS/TLS y cuenta OAuth de sandbox. Probar dos entradas del mismo usuario, enlace de cuenta por identidad confirmada y rechazo de coincidencias de correo; no mapear roles, dominio ni correo de Google a permisos.
- **Keycloak → apps:** probar las rutas de [staging](../README.md#registro-de-callbacks-y-enlaces-pendiente) con builds internas firmadas, Android App Links e iOS Universal Links y `webcredentials`. Chromium comprueba la coincidencia del redirect local; no verifica asociaciones HTTPS, firma, navegador del sistema ni reanudación nativa.
- **BFF:** definir la revocación iniciada por el proveedor. El refresh probado por el guion de este sandbox pertenece al proveedor.
