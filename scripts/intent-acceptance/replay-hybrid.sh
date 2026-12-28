#!/bin/sh
# Run in a V10 checkout with the V9 parent available. Synthetic tests only.
set -eu
: "${KOTLIN_HOME:?path to Kotlin 2.1.0}"
: "${JARS:?directory containing json-20231013.jar}"
: "${ORT_JAR:?onnxruntime-1.22.0.jar from Maven Central}"
: "${CHECKS:?absolute directory containing D.jsonl}"
export _JAVA_OPTIONS='-Dfile.encoding=UTF-8 -Xmx448m -XX:+UseSerialGC -XX:ActiveProcessorCount=3 -XX:TieredStopAtLevel=1'
F=scripts/intent-acceptance
A=src/android/app/src/main
S=$A/java/com/openminis/app/data/repository
base=b2d306ba0fa144bd5ea0b027dcdfe9a1c8f7cb34
tmp=$(mktemp -d); trap 'rm -r "$tmp"' EXIT
check(){ echo "$1  $2" | sha256sum -c -; }
check 3cd8e9a0690b23067cc8daea93225b9930c9dfb01b661923a74261c6c750b3db "$CHECKS/D.jsonl"
check 41bb3b51b6a2e489cd39f538d5a1c74e4333845ab1ccad63e752b6f19ebeee45 "$ORT_JAR"
check b9837c19ce154ff0726d398ee77abbc03a7faf0476c6f93016c84e531be7ebb5 "$A/assets/recall/model.onnx"
check 45bbac6b341c319adc98a532532882e91a9cefc0329aa57bac9ae761c27b291c "$A/assets/recall/vocab.txt"
for src in MemoryRecall RecallCoverage; do git show "$base:$S/$src.kt" > "$tmp/$src.kt"; done
check 25da8497e9f88de069de5ce1ed455ee762285f2d6218c10aaac8c1c11682668b "$tmp/MemoryRecall.kt"
check 749dbcb35393f780848d2d37f425433df48be2d7aafbbaaca35cd98f22bd7319 "$tmp/RecallCoverage.kt"
# Same driver, no scoring argument on V9. Never put labels in a prompt or a logfile.
sed 's/MemoryRecall.task(files, q, similarity = scorer)/MemoryRecall.task(files, q)/' "$F/HybridBench.kt" > "$tmp/HybridBench.kt"
cp=$JARS/json-20231013.jar:$ORT_JAR:$KOTLIN_HOME/lib/kotlin-stdlib.jar
# Never compare V9 with a later checkout mislabeled as V10.
mkdir "$tmp/frozen"
for name in MemoryRecall RecallCoverage RecallLens LocalBge; do
    git show "ce6be61143e43169b88c1f3bdb3f9b833dc1fa05:$S/$name.kt" > "$tmp/frozen/$name.kt"
done
for revision in v9 v10; do
    if test "$revision" = v9; then set -- "$tmp"/*.kt; else set -- "$tmp/frozen/MemoryRecall.kt" "$tmp/frozen/RecallCoverage.kt" "$F/HybridBench.kt"; fi
    "$KOTLIN_HOME/bin/kotlinc" -jvm-target 17 -cp "$cp" -d "$tmp/$revision.jar" "$@" "$tmp/frozen/RecallLens.kt" "$tmp/frozen/LocalBge.kt"
done
for seed in 784 1019; do
    for arm in v9 v10 hybrid; do
        revision=$arm; set --
        if test "$arm" = hybrid; then revision=v10; set -- "$A/assets/recall"; fi
        java -cp "$tmp/$revision.jar:$cp" com.openminis.app.data.repository.HybridBenchKt "$CHECKS/D.jsonl" "$seed" "$@" > "$CHECKS/$arm-$seed.jsonl"
    done
done
python3 "$F/score_hybrid.py" "$CHECKS"
