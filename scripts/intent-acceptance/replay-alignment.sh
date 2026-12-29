#!/bin/sh
# Run from repo root. No device, network or user data. See README.md.
set -eu
: "${KOTLIN_HOME:?Kotlin 2.1.0}" "${JARS:?directory with json-20231013.jar}"
: "${ORT_JAR:?Maven Central onnxruntime-1.22.0.jar}" "${CHECKS:?absolute path with F.jsonl}"
export _JAVA_OPTIONS='-Dfile.encoding=UTF-8 -Xmx448m -XX:+UseSerialGC -XX:ActiveProcessorCount=3 -XX:TieredStopAtLevel=1'
F=scripts/intent-acceptance
A=src/android/app/src/main
S=$A/java/com/openminis/app/data/repository
base=ce6be61143e43169b88c1f3bdb3f9b833dc1fa05
tmp=$(mktemp -d); trap 'rm -r "$tmp"' EXIT
check(){ echo "$1  $2" | sha256sum -c -; }
check 7d5b9d38f7c505f709fcba34d04394e64629d82d46e6600f9afc0efa07153501 "$CHECKS/F.jsonl"
check 13244a883e9dcb694ab94c55ecb4869f88108985e24b28638e17dc41d632e86e "$F/HybridBench.kt"
check 41bb3b51b6a2e489cd39f538d5a1c74e4333845ab1ccad63e752b6f19ebeee45 "$ORT_JAR"
check b9837c19ce154ff0726d398ee77abbc03a7faf0476c6f93016c84e531be7ebb5 "$A/assets/recall/model.onnx"
check 45bbac6b341c319adc98a532532882e91a9cefc0329aa57bac9ae761c27b291c "$A/assets/recall/vocab.txt"
for name in MemoryRecall RecallCoverage RecallLens LocalBge; do
    git show "$base:$S/$name.kt" > "$tmp/$name.kt"
done
cp=$JARS/json-20231013.jar:$ORT_JAR:$KOTLIN_HOME/lib/kotlin-stdlib.jar
for revision in v10 v102; do
    if test "$revision" = v10; then
        set -- "$tmp"/*.kt
    else
        set -- "$S/MemoryRecall.kt" "$S/RecallCoverage.kt" "$S/RecallLens.kt" "$S/RecallEvidence.kt" "$S/RecallClaim.kt" "$S/RecallGrounding.kt" "$S/LocalBge.kt"
    fi
    "$KOTLIN_HOME/bin/kotlinc" -jvm-target 17 -cp "$cp" -d "$tmp/$revision.jar" "$@" "$F/HybridBench.kt"
done
for seed in 784 1019; do
    for arm in v10 v102 v10_bge v102_bge; do
        revision=${arm%_bge}; set --
        if test "$revision" != "$arm"; then set -- "$A/assets/recall"; fi
        java -cp "$tmp/$revision.jar:$cp" com.openminis.app.data.repository.HybridBenchKt \
            "$CHECKS/F.jsonl" "$seed" "$@" > "$CHECKS/$arm-$seed.jsonl"
    done
done
python3 "$F/score_alignment.py" "$CHECKS"
