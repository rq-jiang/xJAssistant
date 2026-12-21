#!/bin/sh
set -eu
cd "$(dirname "$0")/../.."
previous=$(mktemp -d)
trap 'rm -rf "$previous"' EXIT
git archive 4ec3a78 pom.xml src | tar -x -C "$previous"
mvn -o -q -f "$previous/pom.xml" package
export REL05_V9_JAR="$previous/target/enterprise-support-chat-0.1.0.jar"
# Keep the historical V9 → V10 exercise separate from the ACL migration.
mkdir "$previous/v10"
git archive e3c1eae pom.xml src | tar -x -C "$previous/v10"
mvn -o -q -DskipTests -f "$previous/v10/pom.xml" package
export REL05_V10_JAR="$previous/v10/target/enterprise-support-chat-0.1.0.jar"
node verification/v1.1/upgrade.mjs
