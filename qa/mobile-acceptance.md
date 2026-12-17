# Guion de aceptación móvil

Ejecutar en staging con una compilación interna firmada de cada app para
Android e iOS. Usar cuentas sintéticas separadas para cliente, cocina,
despacho y los dos riders. Verificar los resultados en el panel o
reconsultando el mismo pedido desde la app.

| Caso | Acciones | Evidencia esperada |
| --- | --- | --- |
| Acceso y arranque | Iniciar sesión en navegador del sistema con cada app; volver una vez con la app abierta y otra tras cerrarla. Probar también un retorno cancelado y cerrar sesión. | La cuenta correcta se recupera una sola vez. Un retorno cancelado mantiene el acceso cerrado y el logout impide reabrir datos del usuario anterior. |
| Compra y retorno | Añadir un plato, elegir dirección y pagar con una tarjeta 3DS de Stripe test mode. Cerrar la app antes de volver y abrirla por el icono. | Se recupera el mismo intento. El panel recibe un solo pedido pagado; durante la espera se ve que se está verificando el pago. |
| Cobertura y cambio de precio | Cotizar una dirección no cubierta, corregirla y modificar la tarifa antes de confirmar la cotización. | El cliente conserva la cesta y vuelve a revisar el total antes de abrir el pago. |
| Oferta y reasignación | Enviar una oferta a dos riders, aceptarla desde ambos y reasignar desde el panel antes de recoger. | Solo uno queda activo por pedido; al reasignar, el anterior pierde acceso a destino, chat y publicación de ubicación. |
| Trabajo sin red | Marcar listo en cocina. En la app rider, cortar la red cerca de la recogida y restablecerla. Repetir con permiso GPS denegado y con pantalla bloqueada durante el encargo. | La app diferencia estado pendiente y confirmado, recupera el encargo y conserva la navegación. El cliente distingue una ubicación antigua o ausente. |
| Entrega | Introducir un PIN incorrecto y después el PIN vigente; reintentar después de perder la respuesta. | El primer intento no entrega. El segundo completa el pedido una vez. Cliente, rider y panel ven el estado coincidente. |
| Avisos y chat | Denegar push y abrir la app. Enviar el mismo mensaje dos veces desde una asignación vigente; probar lectura desde la anterior. | El estado se recupera sin notificaciones, el mensaje aparece una vez y el rider anterior no ve el hilo actual. |
| Incidencia y reembolso | Simular entrega fallida y solicitar devolución desde soporte. Repetir con confirmación de cargo tras vencimiento. | El cliente ve estado pendiente o final del reembolso. El cargo tardío genera devolución sin pedido para cocina. |

Para cada fila, anotar versión de las apps, SO/dispositivo, referencia del
entorno, ID del pedido o intento de prueba, resultado y evidencia del estado
visible. Omitir tokens, direcciones, coordenadas, PIN y datos de tarjeta.
Un resultado con mock se etiqueta como tal; solo el recorrido con los
proveedores de prueba y dispositivos acredita la aceptación nativa.
