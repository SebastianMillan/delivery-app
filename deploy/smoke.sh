#!/bin/sh
set -eu

origin=${1:-http://localhost:8088}
origin=${origin%/}

expect_status() {
    expected=$1
    path=$2
    actual=$(curl --silent --show-error --max-time 10 \
        --output /dev/null --write-out '%{http_code}' "$origin$path")
    if [ "$actual" != "$expected" ]; then
        printf '%s: se esperaba HTTP %s, se recibió %s\n' "$path" "$expected" "$actual" >&2
        return 1
    fi
}

expect_status 200 /healthz
expect_status 200 /login
expect_status 204 /api/healthz/live
expect_status 204 /api/healthz/ready
expect_status 200 '/api/catalog/nearby?postalCode=41001'
expect_status 401 /api/product
expect_status 404 /.well-known/delivery-smoke-missing
printf 'Panel, salud y rutas API comprobados en %s\n' "$origin"
