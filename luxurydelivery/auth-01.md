# AUTH-01 · Ámbitos y permisos

`GET /api/v1/me` devuelve los permisos efectivos del usuario autenticado, con IDs en cadenas tal como define BASE-03. Este corte usa el Bearer existente. Los módulos de negocio consultan `AccessScopeService` y comprueban además la sede del recurso, su propietario o la asignación vigente.

| Rol | Ámbito | Permisos |
|---|---|---|
| `PLATFORM_ADMIN` | Plataforma | `platform:admin` |
| `RESTAURANT_ADMIN` | Sede | `catalog:admin`, `staff:admin`, `orders:read` |
| `KITCHEN` | Sede | `orders:read`, `orders:kitchen` |
| `DISPATCHER` | Sede | `orders:read`, `dispatch:write` |
| `SUPPORT` | Sede | `orders:read`, `delivery:override`, `refunds:request` |
| `RIDER` | Oferta propia o asignación autorizada | `orders:read`, `rider:operate` |
| `CLIENT` | Recursos propios | `checkout:write`, `orders:read`, `orders:cancel`, `delivery-pin:read` |

Un admin local puede administrar `KITCHEN`, `DISPATCHER` y `SUPPORT` de sus sedes. Un traslado requiere autoridad en origen y destino. Solo plataforma puede administrar `RESTAURANT_ADMIN` e invitar o retirar `RIDER`. Ninguna operación concede `PLATFORM_ADMIN` ni permite asignarse permisos a uno mismo.

## API interna de invitaciones

| Operación en `AccessScopeService` | Requisito y resultado |
|---|---|
| `issueInvitation(actorId, userId, restaurantId, role)` | Un administrador autorizado invita a otra cuenta existente. Devuelve una vez `id`, token y caducidad de 48 horas. Solo se almacena el hash del token. |
| `acceptInvitation(userId, invitationId, token)` | El destinatario autenticado presenta el token antes de la caducidad. Se revalida el ámbito del emisor, se consume la invitación y se audita el alta en la misma transacción. |
| `revokeInvitation(actorId, invitationId)` | Un administrador autorizado anula una invitación pendiente. Para retirar permisos ya concedidos se usa `revokeMembership` o `revokeRider`. |

El contrato de BASE-03 fija `GET /api/v1/me`. Para exponer invitaciones quedan pendientes el contrato versionado y el canal de entrega. El futuro adaptador debe obtener el actor de la sesión verificada, aplicar las comprobaciones del servicio, proteger las escrituras autenticadas por cookie frente a CSRF y limitar los intentos de aceptación. Mantener el token fuera de URLs, logs y auditoría; marcar las respuestas que lo devuelvan como `no-store`. Antes de habilitar el transporte, probar rechazo entre sedes y destinatarios, caducidad, uso repetido y revocación. Sesión web final y OIDC corresponden a AUTH-02.

## Migración

V10 convierte `EMPLOYEE` en `KITCHEN` en su sede real, sin usar `isBoss` para ampliar privilegios. Solo los subtipos `admin` y `rider` con el rol legacy correspondiente obtienen el permiso global equivalente. La condición de cliente sigue ligada a su cuenta `CLIENT`. V10 descarta contraseñas legibles y marca esas credenciales para restablecimiento. Las altas y ediciones locales escriben BCrypt.

Carga los datos legacy antes de aplicar V10. `PostgresOrderWorkflowTests` copia `global_role_grant` y `restaurant_membership` de la demo H2 después de migrar una base vacía, y comprueba que las asignaciones sobreviven a otro arranque.

Comprueba la actualización en una base PostgreSQL de pruebas con PostGIS mediante `psql -X -f src/test/resources/auth-01/v10-upgrade.sql` desde `luxurydelivery/`. La fixture prueba V1 → datos legacy → V10 dentro de una transacción que revierte al terminar.
