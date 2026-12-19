#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
umask 077
mkdir -p signing
if [ -e signing/abooks.p12 ] || [ -e signing/release.properties ]; then
    echo "Signing files already exist. Refusing to overwrite."
    exit 1
fi
export SIGN_PASSWORD="$(openssl rand -hex 32)"
keytool -genkeypair -storetype PKCS12 -keystore signing/abooks.p12 \
  -alias abooks -storepass:env SIGN_PASSWORD -keypass:env SIGN_PASSWORD \
  -keyalg RSA -keysize 3072 -validity 12000 -dname "CN=ABooks"
printf 'password=%s\n' "$SIGN_PASSWORD" > signing/release.properties
