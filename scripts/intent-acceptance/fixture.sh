#!/bin/sh
# Run from repo root. Requires git history for #776, Kotlin 2.1, Java 17, JSON and coroutines.
set -eu
rev=e51fadab0dc50a3684709afabdb28589e0f047aa
src=src/android/app/src/main/java/com/openminis/app/conversation
out=src/android/app/src/androidTest/assets/lessons-776.b64
KOTLINC=${KOTLINC:-kotlinc}
JARS=${JARS:-/tmp/jars}
lib=$(cd "$(dirname "$(command -v "$KOTLINC")")/../lib" && pwd)
cp="$JARS/json-20231013.jar:$JARS/kotlinx-coroutines-core-jvm-1.9.0.jar"
tmp=$(mktemp -d)
trap 'rm -r "$tmp"' EXIT
mkdir "$tmp/a" "$tmp/b"
echo "Original writer: $rev"
for file in ProjectLessons ProjectRanking ProjectMemorySpace TurnIntent; do
    git show "$rev:$src/$file.kt" > "$tmp/$file.kt"
    sha256sum "$tmp/$file.kt" | sed 's@ .*/@  @'
done
# Only TurnScope is referenced; do not compile the Android chat stack into the legacy process.
{ head -1 "$tmp/TurnIntent.kt"; grep '^internal data class TurnScope(' "$tmp/TurnIntent.kt"; } > "$tmp/Scope.kt"
"$KOTLINC" -jvm-target 17 -classpath "$cp" -d "$tmp/old.jar" "$tmp"/Project*.kt "$tmp/Scope.kt" scripts/intent-acceptance/Legacy776.kt
run() { java -ea -cp "$tmp/old.jar:$cp:$lib/kotlin-stdlib.jar" com.openminis.app.conversation.Legacy776Kt "$@"; }
# Generation is explicit: the old writer creates random versions and confirmation IDs.
if [ "${1:-}" = --generate ]; then
    mkdir -p "$(dirname "$out")"
    test ! -e "$out"
    run generate "$tmp/a" "$tmp/new.b64"
    run verify "$tmp/b" "$tmp/new.b64"
    cp "$tmp/new.b64" "$out"
else
    run verify "$tmp/b" "$out"
fi
sha256sum "$out"
