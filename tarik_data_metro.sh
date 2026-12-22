#!/usr/bin/env bash
set -euo pipefail

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$DIR"

JAR="${IFX_JDBC_JAR:-ifxjdbc.jar}"
if [[ ! -f "$JAR" ]]; then
  echo "ERROR: Driver JDBC Informix ($JAR) tidak ditemukan di $DIR"
  echo "Letakkan ifxjdbc.jar di folder ini atau set env IFX_JDBC_JAR=/path/to/ifxjdbc.jar"
  exit 1
fi

echo "Menarik data sales dari database Informix via JDBC..."
java -cp ".:$JAR" PullMetroSales.java "$@"

echo "Selesai. Dashboard: $DIR/metro-dsr-viewer.html"
