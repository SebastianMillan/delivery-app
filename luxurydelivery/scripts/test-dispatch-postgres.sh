#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/.."
pgbin="${PGBIN:-$(pg_config --bindir)}"
port="${DSP_TEST_PG_PORT:-55491}"
if [[ ! "$port" =~ ^[1-9][0-9]{0,4}$ ]] || (( port > 65535 )); then
    printf 'DSP_TEST_PG_PORT debe ser un puerto entre 1 y 65535.\n' >&2
    exit 2
fi
work="$(mktemp -d "${TMPDIR:-/tmp}/delivery-dsp-pg.XXXXXX")"
cleanup() {
    if [[ -f "$work/data/postmaster.pid" ]]; then
        "$pgbin/pg_ctl" -D "$work/data" -m fast -w stop
    fi
}
trap cleanup EXIT

export DB_USER=dispatch_test DB_URL="jdbc:postgresql://127.0.0.1:$port/postgres"
DB_PASSWORD="$(openssl rand -hex 24)"
export DB_PASSWORD
printf '%s\n' "$DB_PASSWORD" > "$work/password"
chmod 600 "$work/password"
"$pgbin/initdb" -D "$work/data" -U "$DB_USER" --auth=scram-sha-256 --pwfile="$work/password" \
    > "$work/init.log"
rm "$work/password"
"$pgbin/pg_ctl" -D "$work/data" -l "$work/postgres.log" \
    -o "-h 127.0.0.1 -p $port -c unix_socket_directories=" -w start
printf 'PostgreSQL desechable y logs en %s\n' "$work"
./mvnw -Ddsp01.postgres.tests=true -Dtest=PostgresDispatchTests,PostgresDeliveryProofTests test
