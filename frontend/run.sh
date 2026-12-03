#!/usr/bin/env bash
set -euo pipefail

case "${1:-customer}" in
    customer) main_class=bookstore.desktop.CustomerApp ;;
    manager) main_class=bookstore.desktop.ManagerApp ;;
    *) echo "Usage: $0 [customer|manager]" >&2; exit 2 ;;
esac

frontend_dir="$(cd "$(dirname "$0")" && pwd)"
javafx_lib="${JAVAFX_LIB:-/Applications/JavaFX/javafx-sdk-25/lib}"
if [[ ! -f "$javafx_lib/javafx.controls.jar" ]]; then
    echo "Set JAVAFX_LIB to the lib directory of your JavaFX SDK." >&2
    exit 1
fi

gson_jar="${GSON_JAR:-$frontend_dir/target/dependency/gson-2.13.1.jar}"
if [[ ! -f "$gson_jar" && -z "${GSON_JAR:-}" ]]; then
    if ! command -v mvn >/dev/null; then
        echo "Install Maven or set GSON_JAR to a local Gson 2.13.1 jar." >&2
        exit 1
    fi
    mvn -q -f "$frontend_dir/pom.xml" dependency:copy-dependencies
fi
if [[ ! -f "$gson_jar" ]]; then
    echo "Set GSON_JAR to a local Gson 2.13.1 jar." >&2
    exit 1
fi

java_bin=java
javac_bin=javac
if [[ -n "${JAVA_HOME:-}" ]]; then
    java_bin="$JAVA_HOME/bin/java"
    javac_bin="$JAVA_HOME/bin/javac"
fi

classes="$(mktemp -d "${TMPDIR:-/tmp}/bookstore-frontend.XXXXXX")"
trap 'rm -rf "$classes"' EXIT

"$javac_bin" --module-path "$javafx_lib" --add-modules javafx.controls,javafx.web \
    -cp "$gson_jar" -d "$classes" "$frontend_dir"/src/bookstore/desktop/*.java
"$java_bin" --module-path "$javafx_lib" --add-modules javafx.controls,javafx.web \
    --enable-native-access=javafx.graphics,javafx.web \
    -cp "$classes:$frontend_dir/resources:$gson_jar" "$main_class"
