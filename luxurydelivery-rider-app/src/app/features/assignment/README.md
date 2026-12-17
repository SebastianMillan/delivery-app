# Encargo de reparto · RID-02

Desde `luxurydelivery-rider-app/`, ejecuta `npm ci` y `npm run start:demo`.
En `http://localhost:4400`, activa `DEMO-ALBA` o `DEMO-MATEO`, marca **Disponible para repartir** y abre **Ver ofertas y encargo**. La ruta `/turno/encargo` pide un turno demo activo. El build normal conserva la pantalla de acceso cerrado.

1. Acepta la oferta antes de que expire. Para probar una carrera perdida, abre **Controles de la simulación**, pulsa **Simular que otro rider acepta** e intenta aceptar. La oferta no incluye la dirección del cliente.
2. Vuelve al turno y entra otra vez: se recupera el encargo activo. Mientras el pedido está en preparación no se puede recoger. Pulsa **Simular que el pedido está listo** y confirma la recogida; entonces verás el destino.
3. Usa el PIN ficticio de BASE-03 (`042830`) para entregar. Prueba antes `000002` para ver cómo se rechaza un PIN incorrecto. Si activas **Perder la próxima respuesta**, la acción permanece pendiente hasta que pulses **Consultar estado y reintentar**.

### Contrato y límites

- `RiderAssignmentFlow` usa los [tipos generados de BASE-03](../../../../../contracts/generated/api-v1.d.ts). Tras un corte relee el encargo por ID, el activo o las ofertas vigentes según la acción. Devuelve `pending` mientras no haya respuesta, `confirmed` cuando recibe el comprobante del comando y `reconciled` cuando obtiene un estado actual por lectura. Si reenvía, conserva actor, recurso, `requestId`, versión y cuerpo. La ausencia de una oferta vigente por sí sola no acredita una aceptación o un rechazo.
- `RiderAssignmentMock` usa las [fixtures HTTP de BASE-03](../../../../../contracts/fixtures/http.json) y un reloj inyectado; la demo lo ancla al 15 de enero de 2030, un minuto antes del vencimiento de la oferta. Los límites de PIN y códigos sin fixture son ilustrativos hasta DSP-02. El mock es un solo escenario en memoria y una recarga completa inicia otro; no persiste el PIN ni comandos de la app. Cada perfil consulta únicamente su encargo.
- La UI muestra la dirección ficticia tras recoger y retira el destino cuando termina. El mock permite consultar por ID el encargo completado, sin dirección. El historial paginado, las incidencias, los mapas y las pruebas nativas quedan pendientes de la integración con DSP-02 y RID-01.

Verificación desde el módulo: `npm test`, `npm run build` y `npm run build:demo`.
