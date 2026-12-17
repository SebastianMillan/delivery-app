# GEO-01 · Direcciones verificadas en sandbox

Las rutas de GEO requieren ambos perfiles: `postgres,geo-sandbox`. Arranca desde
`luxurydelivery/` con un PostgreSQL/PostGIS de pruebas y las variables `DB_URL`,
`DB_USER`, `DB_PASSWORD` y `JWT_SECRET` del [arranque local](../readme.md#instalación-y-arranque):

```bash
SERVER_ADDRESS=127.0.0.1 SPRING_PROFILES_ACTIVE=postgres,geo-sandbox ./mvnw spring-boot:run
```

Usa el Bearer de una cuenta cliente ficticia. `POST /api/v1/addresses` recibe
una sola propiedad, `fixture`. Las direcciones, coordenadas e instrucciones
son fijas y no se consulta ningún servicio remoto.

| Fixture | Resultado |
|---|---|
| `INSIDE`, `EDGE`, `OUTSIDE` | `201` con `addressId`, dirección e intervalo simulado de ruta. |
| `AMBIGUOUS` | `422 geo.address-ambiguous`; reenvía la fixture del candidato elegido. |
| `NO_ROUTE` | `422 geo.route-unavailable`; elige otro destino. |
| `PROVIDER_UNAVAILABLE` | `422 geo.geocoder-unavailable`; reintenta o elige otro destino. |

Pasa el `addressId` a `POST /api/v1/coverage/checks` junto con el `restaurantId`
como cadena decimal. El restaurante de pruebas necesita política, horario y un
polígono configurados por CAT-02. El polígono de ejemplo que permite comprobar
`INSIDE` y `EDGE`, y excluye `OUTSIDE`, es `POLYGON((0 0,4 0,4 4,0 4,0 0))`.
Un destino ajeno responde igual que uno inexistente (`404`). El resultado de
cobertura usa la tarifa y la ventana de CAT-02; el intervalo de ruta es el del
mock con origen fijo. Reenviar una fixture para rectificar crea una referencia
inmutable nueva.

ORD-01 puede congelar `VerifiedAddressResolver.resolve(addressId, customerId)`
en su cotización y comprobar en ese momento el punto con
`VerifiedDeliveryCoverage.checkForQuote`. La consulta toma el ID del cliente
autenticado, nunca un ID elegido por el cliente. Un resolver ausente, una
referencia desconocida o un destino ajeno deben impedir cotizar.

Con una base PostGIS vacía, la prueba siguiente prepara sus propias cuentas,
ventanas y zona, y reproduce el recorrido por HTTP:

```bash
./mvnw -Dgeo01.postgres.tests=true -Dtest=PostgresVerifiedAddressTests,SandboxGeographyGateTests test
```

La CI ejecuta este corte contra su PostgreSQL/PostGIS de pruebas.

La navegación para un encargo autorizado y un proveedor de mapas licenciado
quedan fuera de este corte sintético.
