#!/bin/sh
# From the checked-out V9 repository root. No SDK, model, project state or network.
set -eu
export LC_ALL=C.UTF-8
export _JAVA_OPTIONS='-Dfile.encoding=UTF-8 -Xmx256m -XX:+UseSerialGC -XX:ActiveProcessorCount=2 -XX:TieredStopAtLevel=1'
K=${KOTLIN_HOME:-/tmp/rma-v6/kotlinc}
J=${JARS:-/tmp/jars}/json-20231013.jar
S=src/android/app/src/main/java/com/openminis/app/data/repository/MemoryRecall.kt
F=scripts/intent-acceptance
C=${CHECKS:-../lab9/checks}
mkdir -p "$C"
check() { echo "$1  $2" | sha256sum -c -; }
check 5977637d7c7249062c864b03d73ab86f8d7cea4a5de5cf3f78e34deedb6e3bad "$F/SealedCases.jsonl"
check 109e9490472fad50103f551e922df2fe6098adb7e91a59853e127d203f3b8c7a "$F/ScopeValidation.kt"
check 6b58060184c74b08eefa2e96145ea5ce64b09e072a9f2e905cdfaaf972c57fa8 "$F/FinalHoldout.kt"
check 020e7bbaddb93e1a54c485525f6068bb66c0071a4d969c22d6ea8a69b269f484 "$F/Unseen9B.jsonl"
check ad6770df5b4460ff5c83e3473be9a4ba3f5992ecbad3abecf522fa4b38f99205 "$F/BlindRecall.kt"
tmp=$(mktemp -d); trap 'rm -r "$tmp"' EXIT
git show 50411bb6e2c2091d7793ac8b7ae87c890d67af32:"$S" > "$tmp/MemoryRecall.kt"
check 938fb4a49477ff77daab01a3da068bbe915402ef4bb1872dfd1a00d592fec4fa "$tmp/MemoryRecall.kt"
for rev in v8 v9; do
  if [ "$rev" = v8 ]; then
    set -- "$tmp/MemoryRecall.kt"
  else
    git show b2d306ba0fa144bd5ea0b027dcdfe9a1c8f7cb34:"$S" > "$tmp/MemoryRecall.kt"
    git show b2d306ba0fa144bd5ea0b027dcdfe9a1c8f7cb34:"${S%/*}/RecallCoverage.kt" > "$tmp/RecallCoverage.kt"
    set -- "$tmp/MemoryRecall.kt" "$tmp/RecallCoverage.kt"
  fi
  sha256sum "$@"
  jar="$tmp/$rev.jar"
  "$K/bin/kotlinc" -classpath "$J" -jvm-target 17 -d "$jar" "$@" "$F/ScopeValidation.kt" "$F/FinalHoldout.kt" "$F/BlindRecall.kt"
  run() {
    java -cp "$jar:$J:$K/lib/kotlin-stdlib.jar" "com.openminis.app.conversation.${1}Kt" "$F/${3:-SealedCases.jsonl}" > "$C/$2-$rev.jsonl"
    sha256sum "$C/$2-$rev.jsonl"
  }
  run ScopeValidation dev
  run FinalHoldout former
  run BlindRecall blind
  run BlindRecall holdout Unseen9B.jsonl
done
python3 "$F/score_recall.py" "$C"
