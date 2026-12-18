# GEO-02 · Seguimiento local por asignación

Activa `postgres,dispatch,assignment-tracking` con el Bearer legado y las variables `DB_URL`, `DB_USER`, `DB_PASSWORD` y `JWT_SECRET`. Para realizar recogida y entrega con el PIN del entorno local, activa también `delivery-proof` y configura [`APP_DISPATCH_PIN_SECRET`](dispatch-02.md). Flyway añade V120 después de V115; las rutas de seguimiento están desactivadas por defecto.

| Operación | Cuenta | Resultado |
| --- | --- | --- |
| `PUT /api/v1/assignments/{assignmentId}/location` | Rider asignado | `204` sin cuerpo, con la muestra aceptada o el último envío confirmado. |
| `GET /api/v1/assignments/{assignmentId}/location` | Rider asignado o cliente titular | Última posición y antigüedad. |
| `GET /api/v1/orders/{orderId}/tracking` | Cliente titular | Misma lectura, sin necesidad de conocer la asignación. |

Las tres operaciones requieren una reserva DSP vigente y un pedido activo en `ON_DELIVERY`. Revalidan la identidad propia y la reserva en la transacción que bloquea el pedido. Un encargo ajeno, anterior, terminado o aún sin recoger devuelve `404`. Las respuestas de posición y confirmación llevan `Cache-Control: no-store`; no se aceptan parámetros de consulta.

## Envío, reintento y retención

- Envía un solo objeto JSON de hasta 1 KiB: `latitude` −90 a 90, `longitude` −180 a 180, `accuracyMeters` mayor que 0 y hasta 1.000, `sequence` entero positivo seguro en JavaScript y `sampledAt` ISO 8601 con zona, hasta milisegundos. La captura debe ser posterior o igual a la recogida; tolera hasta 60 s de retraso y 5 s de adelanto.
- Una muestra nueva cada 5 s por asignación, según el servidor. La secuencia y la hora deben aumentar, aunque se salten secuencias. Ante `429`, espera los segundos de `Retry-After`. En una desconexión mantén, como máximo, la última muestra del encargo; descártala si cambió la asignación.
- Repetir la última muestra aceptada con los mismos valores mientras se conserve devuelve `204` sin tocar la antigüedad ni el límite. Una muestra anterior, una repetición con datos distintos o sin posición ya retenida devuelve `409`. No se guarda un registro de reintentos.
- La posición es `CURRENT` antes de 30 s, `LAST_KNOWN` desde los 30 s, y `UNAVAILABLE` al llegar a 10 min o si nunca se recibió una muestra. `ageSeconds` cuenta segundos enteros desde `sampledAt` (mínimo cero); cuando no hay posición, ambos campos son `null`.
- Hay una sola fila por asignación. La tarea PostgreSQL borra los valores GPS caducados cada minuto, aun al desactivar el perfil HTTP. La secuencia y horas se conservan hasta que DSP libera la reserva. La liberación borra la fila en la misma transacción; la API corta lecturas y escrituras de inmediato.
- Mantén desactivadas la captura de cuerpos HTTP y la captura de parámetros SQL. En el PostgreSQL de pruebas usa `log_error_verbosity=terse`, `log_parameter_max_length=0` y `log_parameter_max_length_on_error=0` para evitar detalles de filas y parámetros en el log del servidor. El backend no emite eventos de ubicación.

## Simular con datos ficticios

Desde `luxurydelivery/`, apunta las variables `DB_*` a una base PostgreSQL/PostGIS desechable y ejecuta:

```bash
./mvnw -Dgeo02.postgres.tests=true -Dtest=PostgresAssignmentLocationTests test
```

El simulador integrado crea un encargo real mediante DSP y ejecuta la recogida. Envía 12 muestras sintéticas a intervalos virtuales de 5 s, reconsulta cada una como cliente y mide el tiempo total de las 24 peticiones. Avanza el reloj para comprobar caducidad y limpieza sin esperas. Las otras pruebas cubren reintentos simultáneos, límite, validación, revocación concurrente, cambio de asignación y entrega. Usa las [fixtures HTTP](../contracts/fixtures/http.json) para simular los mismos estados en los consumidores del contrato.

ETA con GPS, mapas, envío nativo, calibración y medición de capacidad sostenida quedan para otro corte.
