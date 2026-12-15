#!/usr/bin/env bash
set -euo pipefail
mkdir -p vendor
fetch() {
  local jar="vendor/${1##*/}.jar"
  if echo "$2  $jar" | sha256sum --check --status 2>/dev/null; then
    echo "$jar: OK"
    return 0
  fi
  local base tmp
  tmp=$(mktemp "$jar.XXXXXX")
  for base in https://maven-central.storage-download.googleapis.com/maven2 https://repo.maven.apache.org/maven2; do
    if curl --proto '=https' --proto-redir '=https' -fsSL --retry 2 --connect-timeout 10 --max-time 60 "$base/$1.jar" -o "$tmp" &&
        echo "$2  $tmp" | sha256sum --check --status; then
      mv -f "$tmp" "$jar"
      echo "$jar: OK"
      return 0
    fi
  done
  rm -f "$tmp"
  echo "No verified download for $jar" >&2
  return 1
}
fetch com/google/zxing/core/3.5.3/core-3.5.3 8d8064c1636fdaef7189dd9055c7d59950a8940a12f2293956446ec3c109fd82
fetch com/squareup/okhttp3/okhttp/3.14.9/okhttp-3.14.9 2570fab55515cbf881d7a4ceef49fc515490bc027057e666776a2832465aeca0
fetch com/squareup/okio/okio/1.17.2/okio-1.17.2 f80ce42d2ffac47ad4c47e1d6f980d604d247ceb1a886705cf4581ab0c9fe2b8
