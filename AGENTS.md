# Luxury Delivery

- Consulta el [arranque local](readme.md#instalación-y-arranque) para seleccionar las versiones de Java, Node y npm, configurar `JWT_SECRET` y probar la demo en los tres módulos.
- Backend: `luxurydelivery/src/main/java/com/deliverysl/luxurydelivery/`. Sigue el paquete del dominio y sus capas `controller`, `service`, `repository`, `dto` y `mapper`. Al cambiar una ruta o su respuesta, comprueba la interfaz `*ControllerSwagger` y el servicio Angular que la consume.
- Angular: `luxurydelivery-frontend/src/app/` es el panel y `luxurydelivery-customer-app/src/app/` la app cliente. En cada módulo, las pantallas, modelos y servicios van en `features/`; la configuración HTTP, los guards y los interceptores viven en `core/`. Reutiliza el token `API_BASE_URL` del módulo para llamar al backend.
- Antes de cambiar HTML, CSS o JavaScript del navegador, consulta `modern-web-guidance` cuando esté disponible y las guías de la versión de Angular del proyecto.
- Verifica Java con `./mvnw test` desde `luxurydelivery/`. Para Angular, instala con `npm ci` y compila con `npm run build` desde el módulo afectado; en la app cliente, ejecuta también `npm test -- --watch=false`. Si cambia un contrato HTTP, verifica la API y las aplicaciones que lo consumen.
- Los datos base se definen en `luxurydelivery/src/main/resources/import.sql`. Amplía el catálogo ficticio en `demo-data.sql`, que solo se carga con el perfil local `demo`. Los archivos binarios de `luxurydelivery/db/` no se usan con la configuración por defecto.
