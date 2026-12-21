#!/usr/bin/env bash
# One database and one user per service, in the one PostgreSQL container. The image runs this only
# when the data volume is new: after an upgrade that adds a database, create it by hand on the old volume
# (CREATE USER, CREATE DATABASE; see the upgrade notes in README.md), no `down -v` needed.
set -euo pipefail

create_database() {
    local name=$1 password=$2
    psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname postgres \
        -v name="$name" -v password="$password" <<'SQL'
CREATE USER :"name" WITH PASSWORD :'password';
CREATE DATABASE :"name" OWNER :"name";
SQL
}

create_database catalog "${CATALOG_DB_PASSWORD:-catalog}"
create_database inventory "${INVENTORY_DB_PASSWORD:-inventory}"
create_database payment "${PAYMENT_DB_PASSWORD:-payment}"
create_database orders "${ORDERS_DB_PASSWORD:-orders}"
create_database wallet "${WALLET_DB_PASSWORD:-wallet}"
create_database shipping "${SHIPPING_DB_PASSWORD:-shipping}"
create_database notification "${NOTIFICATION_DB_PASSWORD:-notification}"
create_database order_query "${ORDER_QUERY_DB_PASSWORD:-order_query}"
