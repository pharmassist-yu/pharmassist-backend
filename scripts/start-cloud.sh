#!/bin/sh
set -eu

# Render supplies plaintext secret files. Decode the reviewed PKCS12 at runtime only.
# Other hosts may keep using DB_TRUSTSTORE_URL with a directly mounted PKCS12.
encoded=/etc/secrets/mysql-truststore.p12.b64
if [ -e "$encoded" ]; then
    if [ -n "${DB_TRUSTSTORE_URL:-}" ]; then
        echo 'Cloud startup configuration [TRUSTSTORE_SOURCE_CONFLICT]: use either the encoded secret file or DB_TRUSTSTORE_URL.' >&2
        exit 1
    fi
    umask 077
    secret_dir=$(mktemp -d /tmp/pharmassist-truststore.XXXXXX)
    decoded=$secret_dir/mysql-truststore.p12
    if ! base64 --decode "$encoded" > "$decoded" 2>/dev/null || [ ! -s "$decoded" ]; then
        rm -f -- "$decoded"
        rmdir -- "$secret_dir"
        echo 'Cloud startup configuration [TRUSTSTORE_DELIVERY]: the encoded secret file must be readable, nonempty and valid base64.' >&2
        exit 1
    fi
    chmod 0400 "$decoded"
    export DB_TRUSTSTORE_URL="file:$decoded"
fi

exec java -XX:MaxRAMPercentage=75.0 -jar /app/app.jar "$@"
