#!/bin/sh
set -eu
umask 077
here=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd -P)
base=${1:-}
case ${2:-legacy} in
    legacy) source=TrialReplay.kt; entry=TrialReplayKt ;;
    decisions) source=DecisionReplay.kt; entry=DecisionReplayKt ;;
    methods) source=MethodReplay.kt; entry=MethodReplayKt ;;
    *) echo 'expected legacy, decisions or methods' >&2; exit 2 ;;
esac
if [ "$#" -gt 2 ] || [ ! -f "$base" ]; then
    echo 'usage: run.sh production-test.jar [legacy|decisions|methods]' >&2; exit 2
fi
base=$(realpath "$base")
cd "$here"
tmp=$(mktemp -d "${TMPDIR:-/tmp}/replay.XXXXXXXX")
trap 'rm -rf -- "$tmp"' EXIT
trap 'exit 1' HUP INT TERM
export TMPDIR="$tmp" HOME="$tmp" TZ=UTC
unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS JDK_JAVA_OPTIONS CLASSPATH
# Also disable JVM perf files for kotlinc's java -version probe.
export JDK_JAVA_OPTIONS="-XX:-UsePerfData -Djava.io.tmpdir=\"$tmp\" -Duser.home=\"$tmp\""
export JAVA_OPTS='-Dfile.encoding=UTF-8 -Xmx410m -XX:ActiveProcessorCount=2 -XX:+UseSerialGC -XX:TieredStopAtLevel=1'
k=/tmp/kotlinc
cp=$base
for j in /tmp/jars/*.jar; do cp="$cp:$j"; done
"$k/bin/kotlinc" -jvm-target 17 -Xfriend-paths="$base" -cp "$cp" -d "$tmp/replay.jar" "$source" >&2
java $JAVA_OPTS -ea -cp "$tmp/replay.jar:$cp:$k/lib/kotlin-stdlib.jar" "com.openminis.app.conversation.$entry"
