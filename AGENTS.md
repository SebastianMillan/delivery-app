# Luxury Delivery

- Usa [readme.md](readme.md) para arrancar los dos módulos, configurar `JWT_SECRET` y comprobar el entorno local.
- Backend: `luxurydelivery/src/main/java/com/deliverysl/luxurydelivery/`. Sigue el paquete del dominio y sus capas `controller`, `service`, `repository`, `dto` y `mapper`. Al cambiar una ruta o su respuesta, comprueba la interfaz `*ControllerSwagger` y el servicio Angular que la consume.
- Frontend: `luxurydelivery-frontend/src/app/`. Las pantallas, modelos y servicios van en `features/`; la configuración HTTP, los guards y los interceptores viven en `core/`. Reutiliza el token `API_BASE_URL` para llamar al backend.
- Antes de cambiar HTML, CSS o JavaScript del navegador, consulta `modern-web-guidance` cuando esté disponible y las guías de la versión de Angular del proyecto.
- Para cambios en Java ejecuta `./mvnw test` desde `luxurydelivery/`; para cambios en Angular ejecuta `npm run build` desde `luxurydelivery-frontend/`. Si cambia un contrato HTTP, verifica ambos módulos.
- Los datos base se definen en `luxurydelivery/src/main/resources/import.sql`. Amplía el catálogo ficticio en `demo-data.sql`, que solo se carga con el perfil local `demo`. Los archivos binarios de `luxurydelivery/db/` no se usan con la configuración por defecto.
