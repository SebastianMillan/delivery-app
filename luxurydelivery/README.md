# Persistencia del backend

Ejecuta los comandos de esta guía desde `luxurydelivery/` con JDK 21.

| Perfil Spring | Base de datos | Inicialización |
| --- | --- | --- |
| Predeterminado | H2 en memoria | Hibernate `create-drop` e `import.sql` |
| `demo` | H2 en memoria | Añade `demo-data.sql` y activa el pago simulado |
| `postgres` | PostgreSQL persistente con PostGIS | Flyway migra `delivery`; Hibernate valida las tablas. La semilla solo contiene el tipo y el restaurante centinela. |

Si se activan `postgres` y `demo` juntos, la configuración `demo` queda desactivada. El perfil `postgres` requiere `DB_URL`, `DB_USER`, `DB_PASSWORD` y el `JWT_SECRET` de la API. Para una base existente sin Docker, instala PostGIS en `public` con un rol administrador y da al usuario de migración permisos para crear o administrar el esquema `delivery`.

## PostgreSQL local

Docker Compose usa PostgreSQL 18 con PostGIS 3.6 y un volumen persistente. El puerto se publica solo en loopback. `DB_PORT` permite usar otro puerto si 5432 está ocupado.

```bash
export DB_USER=delivery
export DB_PASSWORD="$(openssl rand -hex 24)"
export DB_URL="jdbc:postgresql://127.0.0.1:${DB_PORT:-5432}/luxury_delivery"
export JWT_SECRET="$(openssl rand -hex 32)"

docker compose up -d --wait db
SPRING_PROFILES_ACTIVE=postgres SERVER_ADDRESS=127.0.0.1 ./mvnw spring-boot:run
```

Consulta `http://127.0.0.1:8080/catalog/nearby?postalCode=41001`: con la base recién creada devuelve `[]`. Los valores `POSTGRES_*` se aplican al inicializar el volumen; conserva la contraseña local mientras lo reutilices. `docker compose down` conserva el volumen.

`V1` es la migración inicial. Coordina el siguiente número antes de añadir DDL. Flyway rechaza un esquema `delivery` no vacío sin historial; revisa su procedencia antes de intentar migrarlo. Un cambio de entidades debe ir acompañado de la migración correspondiente.

## Pruebas

```bash
./mvnw test
./mvnw -Dpostgres.tests=true -Dtest=PostgresOrderWorkflowTests test
```

El segundo comando levanta un PostGIS desechable mediante Testcontainers. También admite PostgreSQL local: crea una base nueva para cada ejecución, instala `postgis` en `public`, y pasa su URL JDBC, usuario y contraseña mediante `BASE02_TEST_DB_URL`, `BASE02_TEST_DB_USER` y `BASE02_TEST_DB_PASSWORD`. La prueba escribe datos ficticios en el destino.

La suite comprueba que PostgreSQL arranca sin las semillas de H2, copia filas de una instancia H2 de demo con carrito, sincroniza sus secuencias y vuelve a abrir la aplicación sobre PostgreSQL. Reutiliza el flujo de pedidos, incluidas las carreras de recogida/reasignación y reintentos de checkout. La copia de H2 vive en la prueba y cubre esa fixture; `db/` contiene archivos históricos que el arranque actual no usa.

Para probar la cobertura PostGIS, apunta `DB_URL`, `DB_USER` y `DB_PASSWORD`
a una base desechable y ejecuta:

```bash
./mvnw -Dcat02.postgres.tests=true -Dtest=PostgresDeliveryCoverageTests test
```

La suite comprueba bordes y prioridad de zonas, horario local, cierres,
pausas, tarifa y mínimo. CI activa ambas suites de PostgreSQL.

## Copia y restauración en una base aislada

Para ensayar con datos ficticios usa como origen una base PostgreSQL donde ya hayas ejecutado la prueba anterior con `BASE02_TEST_DB_URL`. Detén los escritores y utiliza clientes `pg_dump` y `pg_restore` de la misma versión mayor que el servidor. Si inventarias otro entorno persistente, confirma primero qué lo escribe, su versión, el esquema y los permisos.

En una terminal Bash con `PGHOST`, `PGPORT` y la autenticación local configurados, ajusta `origen` y `destino`. El destino debe ser una base nueva con PostGIS instalado en `public`, sin el esquema `delivery`. Usa un rol autorizado en cada base y arranca la API en el destino después de restaurar.

```bash
set -euo pipefail
origen=luxury_delivery_test
destino=luxury_delivery_restore
test "$origen" != "$destino"
backup_dir="$(mktemp -d)"

pg_dump --format=custom --schema=delivery --file="$backup_dir/delivery.dump" "$origen"
pg_restore --exit-on-error --single-transaction --no-owner --no-acl \
  --dbname="$destino" "$backup_dir/delivery.dump"

for db in "$origen" "$destino"; do
  pg_dump --data-only --schema=delivery --no-owner --no-acl \
    --restrict-key=DeliveryBase02RestoreCheck "$db" > "$backup_dir/$db.sql"
done
diff -u "$backup_dir/$origen.sql" "$backup_dir/$destino.sql"
```

La comparación cubre filas y valores de secuencia, incluido el historial Flyway. Si el orden físico difiere, reconcilia por claves antes de interpretar el `diff`; comprueba usuarios, carritos, pedidos, importes por moneda e historial. Arranca la API con `DB_URL` apuntando al destino: Flyway debe validar `V1`, Hibernate debe validar las entidades y los pedidos deben seguir disponibles. Conserva el origen hasta comprobar el destino.
