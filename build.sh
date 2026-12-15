#!/bin/sh
# Wasabi build script (Linux / macOS / Git Bash). Needs a JDK 8 or newer: JAVA_HOME set, or javac/jar on PATH.
# Usage: ./build.sh          build build/Wasabi.jar
#        ./build.sh test     build, then run the offline tests
#        ./build.sh report   build, then retrain every experiment and write report.md (a few minutes)
set -e
cd "$(dirname "$0")"

if [ -n "$JAVA_HOME" ]; then
  JAVAC="$JAVA_HOME/bin/javac"; JAR="$JAVA_HOME/bin/jar"; JAVA="$JAVA_HOME/bin/java"
else
  JAVAC=javac; JAR=jar; JAVA=java
fi

API=lib/spigot-api-1.8.8-shaded.jar
if [ ! -f "$API" ]; then
  echo "[Wasabi] Missing $API. See README.md, section \"Building\"." >&2
  exit 1
fi

# Classpath separator: ';' on Windows (Git Bash / Cygwin), ':' elsewhere
case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*) SEP=';' ;;
  *) SEP=':' ;;
esac

# --release 8 needs JDK 9+; a JDK 8 compiles Java 8 bytecode by default.
if "$JAVAC" -version 2>&1 | grep -q 'javac 1\.8'; then RELEASE="-source 8 -target 8"; else RELEASE="--release 8"; fi

rm -rf build/classes
mkdir -p build/classes
find src/main/java -name '*.java' > build/sources.txt

echo "[Wasabi] Compiling..."
"$JAVAC" $RELEASE -encoding UTF-8 -nowarn -cp "$API" -d build/classes @build/sources.txt
cp src/main/resources/plugin.yml src/main/resources/config.yml src/main/resources/evidence.html build/classes/

rm -f build/Wasabi.jar
"$JAR" cf build/Wasabi.jar -C build/classes .
echo "[Wasabi] Built build/Wasabi.jar"

# The network collector: pure Java, no Bukkit (it only uses the ML classes)
rm -rf build/collector-classes
mkdir -p build/collector-classes
"$JAVAC" $RELEASE -encoding UTF-8 -nowarn -cp build/classes -d build/collector-classes src/collector/java/dev/wasabi/collector/*.java
rm -f build/WasabiCollector.jar
"$JAR" cfe build/WasabiCollector.jar dev.wasabi.collector.Collector -C build/collector-classes . -C build/classes dev/wasabi/ml \
  -C build/classes dev/wasabi/util/MathUtil.class
echo "[Wasabi] Built build/WasabiCollector.jar"

if [ "$1" = "report" ]; then
  "$JAVA" -cp build/classes dev.wasabi.ml.report.TrainingReport .
fi

if [ "$1" = "test" ]; then
  rm -rf build/test-classes
  mkdir -p build/test-classes
  "$JAVAC" $RELEASE -encoding UTF-8 -nowarn -cp "$API${SEP}build/classes${SEP}build/collector-classes" -d build/test-classes \
    src/test/java/dev/wasabi/prediction/SimTest.java src/test/java/dev/wasabi/prediction/EngineTest.java \
    src/test/java/dev/wasabi/prediction/CoreTest.java src/test/java/dev/wasabi/prediction/CheatTest.java \
    src/test/java/dev/wasabi/prediction/MLTest.java src/test/java/dev/wasabi/prediction/AimTest.java src/test/java/dev/wasabi/prediction/EvidenceTest.java \
    src/test/java/dev/wasabi/prediction/InsightTest.java src/test/java/dev/wasabi/prediction/NetworkTest.java || exit 1
  for t in SimTest EngineTest CoreTest CheatTest MLTest AimTest EvidenceTest InsightTest NetworkTest; do
    "$JAVA" -cp "$API${SEP}build/classes${SEP}build/collector-classes${SEP}build/test-classes" dev.wasabi.prediction.$t || exit 1
  done
fi
