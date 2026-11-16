#!/usr/bin/env bash
set -euo pipefail

KEYSTORE_PATH="${SUPERCUT_STORE_FILE:-keystore/supercut.jks}"
KEY_ALIAS="${SUPERCUT_KEY_ALIAS:-supercut}"

if [[ -z "${JAVA_HOME:-}" ]]; then
  echo "ERROR: JAVA_HOME must be set." >&2
  exit 1
fi

if [[ -z "${SUPERCUT_STORE_PASSWORD:-}" ]]; then
  echo "ERROR: SUPERCUT_STORE_PASSWORD environment variable must be set." >&2
  exit 1
fi

"$JAVA_HOME/bin/keytool" -list -v \
  -keystore "$KEYSTORE_PATH" \
  -alias "$KEY_ALIAS" \
  -storepass:env SUPERCUT_STORE_PASSWORD
