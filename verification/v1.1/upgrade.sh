#!/bin/sh
set -eu
cd "$(dirname "$0")/../.."
previous=$(mktemp -d)
trap 'rm -rf "$previous"' EXIT
git archive 4ec3a78 pom.xml src | tar -x -C "$previous"
mvn -o -q -f "$previous/pom.xml" package
export REL05_V9_JAR="$previous/target/enterprise-support-chat-0.1.0.jar"
node verification/v1.1/upgrade.mjs
