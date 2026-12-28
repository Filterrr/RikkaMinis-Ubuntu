#!/bin/sh
# From the checked-out V8 repository root. No SDK, model, project state or network.
set -eu
export LC_ALL=C.UTF-8
export _JAVA_OPTIONS='-Dfile.encoding=UTF-8 -Xmx256m -XX:+UseSerialGC -XX:ActiveProcessorCount=2 -XX:TieredStopAtLevel=1'
K=${KOTLIN_HOME:-/tmp/rma-v6/kotlinc}
J=${JARS:-/tmp/jars}/json-20231013.jar
S=src/android/app/src/main/java/com/openminis/app/data/repository/MemoryRecall.kt
F=scripts/intent-acceptance
C=${CHECKS:-../lab8/checks}
mkdir -p "$C"
check() { echo "$1  $2" | sha256sum -c -; }
check 5977637d7c7249062c864b03d73ab86f8d7cea4a5de5cf3f78e34deedb6e3bad "$F/SealedCases.jsonl"
check 109e9490472fad50103f551e922df2fe6098adb7e91a59853e127d203f3b8c7a "$F/ScopeValidation.kt"
check 6b58060184c74b08eefa2e96145ea5ce64b09e072a9f2e905cdfaaf972c57fa8 "$F/FinalHoldout.kt"
tmp=$(mktemp -d); trap 'rm -r "$tmp"' EXIT
git show 342e5887468d5709edaa15eb3fcc71fe5a023593:"$S" > "$tmp/MemoryRecall.kt"
for rev in v7 v8; do
  p=$S
  if [ "$rev" = v7 ]; then p=$tmp/MemoryRecall.kt; fi
  sha256sum "$p" "$F/BlindRecall.kt"
  "$K/bin/kotlinc" -classpath "$J" -jvm-target 17 -d "$tmp/classes.jar" "$p" "$F/ScopeValidation.kt" "$F/FinalHoldout.kt" "$F/BlindRecall.kt"
  run() { java -cp "$tmp/classes.jar:$J:$K/lib/kotlin-stdlib.jar" "com.openminis.app.conversation.${1}Kt" "$F/SealedCases.jsonl" > "$C/$2-$rev.jsonl"; sha256sum "$C/$2-$rev.jsonl"; }
  run ScopeValidation dev
  run FinalHoldout former
  run BlindRecall blind
done
python3 "$F/score_recall.py" "$C"
