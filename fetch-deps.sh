#!/usr/bin/env bash
set -euo pipefail
mkdir -p vendor
fetch() {
  local jar="vendor/${1##*/}.jar"
  if ! echo "$2  $jar" | sha256sum --check --status 2>/dev/null; then
    curl -fsSL --retry 3 "https://repo.maven.apache.org/maven2/$1.jar" -o "$jar"
  fi
  echo "$2  $jar" | sha256sum --check
}
fetch com/google/zxing/core/3.5.3/core-3.5.3 8d8064c1636fdaef7189dd9055c7d59950a8940a12f2293956446ec3c109fd82
fetch com/squareup/okhttp3/okhttp/3.14.9/okhttp-3.14.9 2570fab55515cbf881d7a4ceef49fc515490bc027057e666776a2832465aeca0
fetch com/squareup/okio/okio/1.17.2/okio-1.17.2 f80ce42d2ffac47ad4c47e1d6f980d604d247ceb1a886705cf4581ab0c9fe2b8
