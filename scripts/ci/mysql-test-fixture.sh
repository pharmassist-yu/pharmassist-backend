#!/usr/bin/env bash
# Disposable MySQL 8.4 fixture for the @IsolatedDatabaseTest gate (TestDatabaseIsolation).
# Creates a nonce-bound synthetic CA, a TLS-only MySQL container published on 127.0.0.1, a
# REQUIRE SSL test account limited to one pharmassist_test_* schema, the fixture manifest and
# random application keys. Nothing here connects to a shared, staging or cloud database.
#
#   scripts/ci/mysql-test-fixture.sh start <work-dir> <env-file>
#   scripts/ci/mysql-test-fixture.sh stop  <work-dir>
#
# The env file holds KEY=VALUE lines for the Maven step (GitHub: append it to $GITHUB_ENV).
# Secrets are never printed. On GitHub Actions they are masked before they are written.
set -euo pipefail

MYSQL_IMAGE="${MYSQL_IMAGE:-mysql:8.4@sha256:32e5836cf9530d670b55a27114f647c7d6bca27efacb87b47f83b41e7362c378}"
command="${1:?start or stop}"
work="${2:?work directory}"

native_path() { if command -v cygpath >/dev/null 2>&1; then cygpath -m "$1"; else printf '%s' "$1"; fi; }
secret() { openssl rand -hex 24; }
key32() { openssl rand -base64 32; }
mask() { if [ -n "${GITHUB_ACTIONS:-}" ]; then echo "::add-mask::$1"; fi; }

if [ "$command" = stop ]; then
  name="$(cat "$work/container" 2>/dev/null || true)"
  if [ -n "$name" ]; then
    docker rm -f -v "$name" >/dev/null 2>&1 || true
    docker volume rm "$name-tls" >/dev/null 2>&1 || true
  fi
  rm -rf "$work"
  exit 0
fi
[ "$command" = start ] || { echo "usage: $0 start|stop <work-dir> [env-file]" >&2; exit 2; }
env_file="${3:?env file}"

mkdir -p "$work"
nonce="$(openssl rand -hex 16)"
schema="pharmassist_test_${nonce:0:12}"
name="pharmassist-ci-mysql-${nonce:0:12}"
root_password="$(secret)"; test_password="$(secret)"; store_password="$(secret)"
rate_key="$(key32)"; tckn_key="$(key32)"; lookup_key="$(key32)"
for value in "$root_password" "$test_password" "$store_password" "$rate_key" "$tckn_key" "$lookup_key"; do mask "$value"; done
echo "$name" > "$work/container"
export MYSQL_ROOT_PASSWORD="$root_password" MYSQL_PWD="$root_password"

# Synthetic CA bound to this run's nonce; server certificate valid for the literal loopback only.
docker volume create "$name-tls" >/dev/null
MSYS_NO_PATHCONV=1 docker run --rm --env PA_NONCE="$nonce" --entrypoint sh \
  --mount "type=volume,src=$name-tls,dst=/tls" "$MYSQL_IMAGE" -c '
set -eu
cd /tls
openssl req -x509 -newkey rsa:2048 -sha256 -days 1 -nodes -keyout ca.key -out ca.pem -subj "/CN=PharmAssist isolated test $PA_NONCE" -addext basicConstraints=critical,CA:TRUE -addext keyUsage=critical,keyCertSign,cRLSign >/dev/null 2>&1
openssl req -newkey rsa:2048 -nodes -keyout server.key -out server.csr -subj "/CN=127.0.0.1" >/dev/null 2>&1
printf "subjectAltName=IP:127.0.0.1\nextendedKeyUsage=serverAuth\nbasicConstraints=CA:FALSE\n" > server.ext
openssl x509 -req -in server.csr -CA ca.pem -CAkey ca.key -CAcreateserial -days 1 -sha256 -extfile server.ext -out server.pem >/dev/null 2>&1
rm -f ca.key server.csr ca.srl server.ext
chown 999:999 server.key; chmod 0400 server.key; chmod 0644 ca.pem server.pem'

MSYS_NO_PATHCONV=1 docker run --detach --name "$name" --publish 127.0.0.1::3306 --env MYSQL_ROOT_PASSWORD \
  --mount "type=volume,src=$name-tls,dst=/tls,readonly" "$MYSQL_IMAGE" \
  --lower-case-table-names=1 --character-set-server=utf8mb4 --collation-server=utf8mb4_0900_ai_ci \
  --sql-mode=ONLY_FULL_GROUP_BY,STRICT_TRANS_TABLES,NO_ZERO_IN_DATE,NO_ZERO_DATE,ERROR_FOR_DIVISION_BY_ZERO \
  --require-secure-transport=ON --ssl-ca=/tls/ca.pem --ssl-cert=/tls/server.pem --ssl-key=/tls/server.key \
  --tls-version=TLSv1.2,TLSv1.3 >/dev/null

root_sql() { docker exec -i --env MYSQL_PWD "$name" mysql --protocol=socket -uroot -N -s "$@"; }
for _ in $(seq 1 90); do
  if [ "$(root_sql -e 'SELECT 1' 2>/dev/null || true)" = 1 ] && docker logs "$name" 2>&1 | grep -q 'port: 3306'; then break; fi
  sleep 2
done
[ "$(root_sql -e 'SELECT 1' 2>/dev/null || true)" = 1 ] || { echo "MySQL fixture did not become ready" >&2; exit 1; }

grant_name="${schema//_/\\_}"
root_sql <<SQL
CREATE DATABASE $schema CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE USER 'pharmassist_test'@'%' IDENTIFIED BY '$test_password' REQUIRE SSL;
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, INDEX, REFERENCES, DROP ON \`$grant_name\`.* TO 'pharmassist_test'@'%';
SQL
server_uuid="$(root_sql -e 'SELECT @@server_uuid')"
version="$(root_sql -e 'SELECT VERSION()')"
port="$(docker port "$name" 3306/tcp | head -1 | sed 's/.*://')"

docker cp "$name:/tls/ca.pem" "$work/ca.pem" >/dev/null
rm -f "$work/trusted.p12"
PA_STORE_PASSWORD="$store_password" keytool -importcert -noprompt -alias ca -file "$(native_path "$work/ca.pem")" \
  -keystore "$(native_path "$work/trusted.p12")" -storetype PKCS12 -storepass:env PA_STORE_PASSWORD >/dev/null

url="jdbc:mysql://127.0.0.1:$port/$schema?sslMode=VERIFY_IDENTITY"
ca_sha="$(openssl x509 -in "$work/ca.pem" -outform DER | openssl dgst -sha256 -r | cut -d' ' -f1)"
store_sha="$(openssl dgst -sha256 -r "$work/trusted.p12" | cut -d' ' -f1)"
created="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
expires="$(date -u -d '+4 hours' +%Y-%m-%dT%H:%M:%SZ 2>/dev/null || date -u -v+4H +%Y-%m-%dT%H:%M:%SZ)"
escape() { printf '%s' "$1" | sed -e 's/:/\\:/g' -e 's/=/\\=/g'; }
cat > "$work/fixture.properties" <<EOF
format=pharmassist-disposable-mysql-v1
authority=generated-local-docker-fixture
nonce=$nonce
jdbcUrl=$(escape "$url")
serverUuid=$server_uuid
truststoreSha256=$store_sha
caSha256=$ca_sha
createdAt=$(escape "$created")
expiresAt=$(escape "$expires")
EOF

store_path="$(native_path "$work/trusted.p12")"
case "$store_path" in /*) store_url="file:$store_path" ;; *) store_url="file:/$store_path" ;; esac
umask 077
cat > "$env_file" <<EOF
SPRING_PROFILES_ACTIVE=staging
SPRING_FLYWAY_ENABLED=true
DB_URL=$url
DB_USERNAME=pharmassist_test
DB_PASSWORD=$test_password
DB_TRUSTSTORE_URL=$store_url
DB_TRUSTSTORE_TYPE=PKCS12
DB_TRUSTSTORE_PASSWORD=$store_password
PHARMASSIST_CORS_ALLOWED_ORIGINS=http://localhost:8081
PHARMASSIST_TEST_DB_URL=$url
PHARMASSIST_TEST_DB_NONCE=$nonce
PHARMASSIST_TEST_DB_SERVER_UUID=$server_uuid
PHARMASSIST_TEST_DB_MANIFEST=$(native_path "$work/fixture.properties")
PHARMASSIST_TEST_MYSQL_VERSION=8.4
PHARMASSIST_RATE_LIMIT_HMAC_KEY=$rate_key
PHARMASSIST_TCKN_ENCRYPTION_KEY=$tckn_key
PHARMASSIST_TCKN_LOOKUP_HMAC_KEY=$lookup_key
EOF
echo "MySQL $version fixture ready on 127.0.0.1:$port, schema $schema"
