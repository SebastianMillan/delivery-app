# AUTH-02 · Identidad OIDC local

## Bearer móvil en `/api/v1/me`

El perfil `mobile-oidc` habilita los tokens móviles en `GET /api/v1/me`, junto al Bearer legado. Configura la audiencia exclusiva de los tokens de acceso móviles, el emisor exacto y el JWKS de ese emisor. El backend espera firmas `RS256`, caducidad y sujeto. Solo consulta las claves de la URL configurada.

Con el [sandbox local](../deploy/auth-sandbox/README.md) en marcha, ejecuta desde `luxurydelivery/`:

```bash
export JWT_SECRET="$(openssl rand -hex 32)"
export APP_AUTH_MOBILE_ISSUER=http://localhost:8180/realms/delivery-sandbox
export APP_AUTH_MOBILE_AUDIENCE=delivery-api-sandbox
export APP_AUTH_MOBILE_JWK_SET_URI="$APP_AUTH_MOBILE_ISSUER/protocol/openid-connect/certs"
./mvnw spring-boot:run -Dspring-boot.run.profiles=demo,mobile-oidc
```

Flyway V55 crea `external_identity` vacía en PostgreSQL. Para la prueba local, toma `iss` y `sub` del token sintético verificado y aprovisiona solo el vínculo de la cuenta demo que hayas elegido:

```sql
INSERT INTO external_identity (id, issuer, subject, user_id)
VALUES (RANDOM_UUID(), 'http://localhost:8180/realms/delivery-sandbox', '<sub verificado>', 103);
```

El ejemplo usa H2 demo (`RANDOM_UUID()`); en PostgreSQL la función equivalente es `gen_random_uuid()`. El vínculo de ensayo no forma parte de las semillas. El flujo de vinculación de cuentas reales debe verificar la posesión de ambas identidades antes de crearlo.

`/api/v1/me` lee los permisos de [AUTH-01](auth-01.md) en cada petición. Un token válido sin vínculo o con la cuenta desactivada recibe `401`. Eliminar el vínculo revoca el acceso móvil en la siguiente petición; retirar un rol o membresía cambia la respuesta aunque el token siga vigente. La invalidación inmediata de un JWT por un logout de Keycloak requiere otro mecanismo; la validación local solo conoce su caducidad y el estado de Luxury Delivery.

## Sesión web con Keycloak local

Con el [sandbox](../deploy/auth-sandbox/README.md) activo y `AUTH_SANDBOX_WEB_SECRET` exportado con el mismo valor que usa su contenedor, ejecuta desde `luxurydelivery/`:

```bash
export JWT_SECRET="$(openssl rand -hex 32)"
./mvnw spring-boot:run -Dspring-boot.run.profiles=demo,web-oidc
```

En el H2 de esa instancia crea el vínculo de ensayo descrito arriba con el `sub` verificado del usuario de Keycloak. Para probar con el cliente demo `demo.catalogo`, usa `user_id = 101`. Abre `http://localhost:8280/auth/session/oauth2/authorization/keycloak` e inicia sesión como `sandbox.user`. El callback registrado responde `204` y establece `luxury_session` para `/auth/session`; responde `401` si falla la validación o si no hay una cuenta activa vinculada. Conserva `localhost` en ambos extremos para respetar el redirect registrado y las cookies.

Para comprobar la restauración, envía `POST /auth/session/refresh` con la cookie recibida y la cabecera `X-Session-Request: 1`. Usa el Bearer local devuelto en `GET /api/v1/me`. `POST /auth/session/logout`, con la misma cookie y cabecera, invalida esa sesión y sus Bearer asociados. Los roles del proveedor se ignoran. El perfil se enlaza a loopback y reutiliza las rutas y protecciones de sesión existentes.

### Acceso desde el panel local

Arranca el sandbox. Para dejar `localhost:8280` al panel, inicia la API en otro puerto libre, por ejemplo `8080`. Usa las mismas variables `JWT_SECRET` y `AUTH_SANDBOX_WEB_SECRET` del arranque directo. Desde `luxurydelivery/`:

```bash
SERVER_PORT=8080 APP_AUTH_WEB_PANEL_ORIGIN=http://localhost:8280 \
  ./mvnw spring-boot:run -Dspring-boot.run.profiles=demo,web-oidc
```

Aprovisiona el mismo vínculo de ensayo en la base de esa API. En otra terminal, desde `luxurydelivery-frontend/`:

```bash
npm ci
PANEL_API_PROXY_TARGET=http://127.0.0.1:8080 npm start -- --configuration panel-oidc
```

Abre [el acceso del panel](http://localhost:8280/login) y elige **Entrar con Keycloak local**. El proxy envía el callback registrado a la API; el navegador recibe la cookie HttpOnly en `/api/auth/session`. El callback vuelve a `/login` en el mismo origen y el panel restaura la sesión y aplica los permisos locales. Una identidad sin vínculo activo, aunque coincida el correo, vuelve al mismo acceso con un mensaje genérico. El enlace solo aparece en la variante `panel-oidc`.

`APP_AUTH_WEB_PANEL_ORIGIN` acepta un origen HTTP de loopback con puerto explícito y sin ruta. Si cambias el origen del panel, registra el callback exacto correspondiente en el cliente `delivery-web` de la fixture y recrea el sandbox. Si dejas la variable sin configurar, el callback directo conserva sus respuestas `204` y `401`.

**Cerrar sesión** revoca la sesión local y sus Bearer, sin cerrar la sesión de Keycloak. Eliminar el vínculo impide nuevos logins OIDC; una sesión web ya emitida requiere baja de la cuenta, sustitución o logout local para revocarla antes de su caducidad. El aprovisionamiento de vínculos reales y la revocación iniciada por el proveedor quedan pendientes.
