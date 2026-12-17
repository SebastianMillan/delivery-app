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

Este corte termina el intercambio OIDC y emite la sesión de la aplicación. La integración con el panel, el cierre o refresh en el proveedor y el aprovisionamiento real del vínculo quedan pendientes. Eliminar el vínculo impide nuevos logins OIDC; una sesión web ya emitida requiere baja de la cuenta, sustitución o logout local para revocarla antes de su caducidad.
