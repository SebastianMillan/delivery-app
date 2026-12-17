# Entornos de API y panel (BASE-04)

Las imágenes de la API y el panel se construyen desde la misma revisión. Nginx sirve Angular y reenvía `/api/` a Spring sin ese prefijo; `/api/v1/` conserva la URI para los futuros contratos versionados. El proxy ajusta `Path` de `luxury_session` para que el navegador la envíe a `/api/auth/session`. `npm start` en el panel sigue usando la API local directa.

## Ensayo local con datos ficticios

Requiere Docker con BuildKit, el plugin Compose, `curl` y OpenSSL. Desde la raíz:

```bash
export JWT_SECRET="$(openssl rand -hex 32)"
docker compose -f compose.app.yaml up --build --wait --wait-timeout 120
sh deploy/smoke.sh
```

Abre <http://localhost:8088/login>, inicia sesión como `demo.admin` con `SoloDemo24!`, recarga la página y cierra sesión. La recarga prueba que sigue disponible la cookie de sesión a través del proxy. La API solo está en la red de Compose; el panel se publica en loopback. Si cambias el puerto, define también `APP_WEB_ORIGIN` con el origen completo y pasa ese origen al guion.

`docker compose -f compose.app.yaml down` para los contenedores. El modo `demo` usa H2 en memoria, cuentas conocidas y pago simulado: se pierde al reiniciar y se usa solo en la máquina local.

## Ensayo persistente tras BASE-01 y BASE-02

Usa una revisión con BASE-01 y BASE-02 integrados. Para el ensayo en `features`, comprueba el conjunto con Spring Boot 4.2 (BASE-05).

Añade `compose.app.postgres.yaml` al Compose de aplicación. Este sustituye `demo` por `postgres`, exige `DB_URL`, `DB_USER` y `DB_PASSWORD` y desactiva Swagger. Flyway migra el esquema `delivery` con PostGIS en `public`. La base se provisiona aparte y el perfil persistente no carga las cuentas `demo.*`.

Para usar PostgreSQL local de BASE-02, detén primero el ensayo `demo` si usa el mismo puerto del panel. Desde la raíz:

```bash
export JWT_SECRET="$(openssl rand -hex 32)"
export DB_USER=delivery
export DB_PASSWORD="$(openssl rand -hex 24)"
export DB_URL=jdbc:postgresql://db:5432/luxury_delivery

local_pg() {
  docker compose -p delivery-local-pg -f compose.app.yaml -f compose.app.postgres.yaml \
    -f luxurydelivery/compose.yaml "$@"
}
local_pg up -d --wait db
local_pg up --build --wait --wait-timeout 120 api web
sh deploy/smoke.sh
```

Con una base externa, omite `-f luxurydelivery/compose.yaml` e indica un host accesible **desde** el contenedor en `DB_URL`. `localhost` dentro de la API es el contenedor. Instala PostGIS en `public` con un rol administrador y permite al usuario de migración crear o administrar `delivery`. Usa una base vacía y aislada, o una fixture sintética de una versión anterior. Para reutilizar la DB local, conserva la contraseña con que inicializaste el volumen y para los servicios con `local_pg down`, sin `-v`.

| Sonda | Resultado esperado |
| --- | --- |
| `/healthz` en el panel | `200` al servir el `index.html` del build. |
| `/api/healthz/live` vía proxy (`/healthz/live` en la API) | `204` si responde el proceso, incluso sin DB. |
| `/api/healthz/ready` vía proxy (`/healthz/ready` en la API) | `204` si valida la conexión JDBC, `503` si no puede hacerlo. El contenedor API comprueba esta ruta antes de iniciar el panel. |

## Preparación de staging HTTPS

Los siguientes pasos son para la puesta en marcha autorizada. Los dominios `.example` son marcadores que deben sustituirse antes de registrar proveedores.

1. Asigna un host de staging, crea DNS para `staging.delivery.example` y, al integrar el IdP, para `id.staging.delivery.example`. Configura TLS con renovación automática y redirección HTTP→HTTPS. El terminador TLS reenvía al panel por loopback, conserva el `Host` público y rechaza los `Host` ajenos. El proxy del panel reemplaza las cabeceras de reenvío del cliente y usa `WEB_PUBLIC_SCHEME=https` para informar del esquema a Spring.
2. Usa una DB/rol de staging con PostGIS y un entorno de secretos independiente. Inyecta `JWT_SECRET`, `DB_URL` (con verificación TLS para una DB remota), `DB_USER` y `DB_PASSWORD` al arrancar. Para Compose, usa un archivo de entorno fuera del repositorio con permisos `0600`; no imprimas `docker compose config` con secretos reales. Fija `APP_WEB_ORIGIN=https://staging.delivery.example`, `WEB_PUBLIC_SCHEME=https` y `APP_AUTH_COOKIE_SECURE=true`. Permite acceso al panel solo a participantes del ensayo. La DB debe contener exclusivamente datos y cuentas sintéticos provisionados para staging.
3. Registra el commit, referencias inmutables de las dos imágenes (`API_IMAGE`, `WEB_IMAGE`), versión de esquema prevista y su par anterior compatible. Para staging, usa ambos ficheros Compose de aplicación y una DB externa. Con el acceso público cerrado, toma un backup y comprueba su restauración en otra base. Deja **un solo** arrancador de API con `SPRING_FLYWAY_ENABLED=true`; con Compose, arranca únicamente `api` y espera a `healthy`. Confirma la versión y los `success` de `delivery.flyway_schema_history`. En caso de fallo, conserva el backup y diagnostica antes de reintentar.
4. Recrea API con `SPRING_FLYWAY_ENABLED=false` para el servicio normal y arranca el panel con las referencias elegidas. Si usas Compose, estos comandos corresponden a los pasos 3 y 4 (`STAGE_ENV` apunta al archivo con secretos y referencias de imagen); comprueba el historial de Flyway entre los dos arranques:

   ```bash
   stage() {
     docker compose --env-file "$STAGE_ENV" -p delivery-staging \
       -f compose.app.yaml -f compose.app.postgres.yaml "$@"
   }
   SPRING_FLYWAY_ENABLED=true stage up -d --no-build --wait api
   # Comprobar delivery.flyway_schema_history antes de continuar.
   SPRING_FLYWAY_ENABLED=false stage up -d --no-build --wait api web
   sh deploy/smoke.sh https://staging.delivery.example
   ```

   Deja `SPRING_FLYWAY_ENABLED=false` en la configuración de servicio para sus siguientes arranques. Prueba login, recarga y logout con una cuenta sintética de staging; comprueba `Secure`, `HttpOnly`, `SameSite=Strict` y `Path=/api/auth/session` en la cookie. Registra commit, imágenes, esquema, hora y resultado sin incluir tokens, contraseñas ni datos de sesión.

### Reversión con PostgreSQL

Si falla el arranque, una sonda o un flujo crítico, cierra el acceso de prueba, conserva la base y recupera el par anterior de imágenes y configuración. Confirma primero que la API anterior acepta el esquema actual. Mantén Flyway desactivado durante el retroceso; usa `up -d --no-build --wait` con las referencias anteriores. Repite el guion y comprueba que la fixture sintética anterior conserva sus cuentas, pedidos, importes e historial. Si el esquema es incompatible, mantén cerradas las escrituras y ensaya la recuperación en otro destino antes de conmutar. Cuando existan pagos externos, conserva webhooks y reconciliación de cargos antes de autorizar una restauración o volver a aceptar ventas.

### Registro de callbacks y enlaces: pendiente

El [sandbox local de AUTH-02](auth-sandbox/README.md) permite probar Keycloak antes de tener DNS, cuentas de proveedor o builds firmadas.

Confirma estos nombres de ruta con `AUTH-02`, `PAY-02`, `CLI-01` y `RID-01` **antes** de darlos de alta. Las rutas son reservas; sin sus implementaciones y las asociaciones firmadas, no se puede certificar un retorno.

| Proveedor o flujo | URL de staging prevista | Pendiente |
| --- | --- | --- |
| Google → broker OIDC | `https://id.staging.delivery.example/realms/delivery/broker/google/endpoint` | DNS/TLS, realm, cuenta OAuth de pruebas y URI exacta del broker. |
| Broker → sesión web | `https://staging.delivery.example/api/login/oauth2/code/keycloak` | Cliente OIDC web y `redirect_uri` pública explícita; probar correlación de sesión y reenvío. |
| Broker → apps cliente/rider | `https://staging.delivery.example/mobile/customer/oidc` y `/mobile/rider/oidc` | Clientes OIDC móviles, IDs de builds de prueba y configuración PKCE. |
| Stripe → API | `https://staging.delivery.example/api/v1/webhooks/stripe` | Cuenta sandbox, secreto de firma del endpoint de staging y contrato; probar que llega el cuerpo original. |
| Checkout → app cliente | `https://staging.delivery.example/mobile/customer/checkout` | Registrar retorno y probar consulta posterior; la redirección no confirma el pago. |
| Android / iOS | `https://staging.delivery.example/.well-known/assetlinks.json` y `/.well-known/apple-app-site-association` | IDs Capacitor: `com.deliverysl.luxurydelivery.customer` y `com.deliverysl.luxurydelivery.rider`. Confirma los IDs de las builds internas, las huellas SHA-256 de Android y, para iOS, el Team ID, la firma y los entitlements `applinks`/`webcredentials`. |

Al recibir los IDs y firmas, sirve los dos archivos reales con `200`, `Content-Type: application/json` y sin redirecciones en el host exacto. Nginx devuelve `404` para asociaciones ausentes y para el espacio `/mobile/` hasta que se configure su respuesta web. Registra los certificados y resultados de `adb shell pm get-app-links <package>`; en iOS y Android prueba retorno OIDC y de compra en dispositivo firmado, con la app abierta y cerrada. Quedan pendientes el DNS, certificados, cuentas sandbox, secretos de proveedores y builds firmados.
