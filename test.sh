#!/bin/bash
# Desktop JVM tests (engine pitch, formats, UI math, ...).
# Usage: ./test.sh [voicebank.zip]
set -e
cd "$(dirname "$0")"
if [ -z "$JAVA_HOME" ] && [ -n "$SYNDROID_TOOLCHAIN" ]; then
  for d in "$SYNDROID_TOOLCHAIN"/jdk-*/; do [ -x "${d}bin/javac" ] && JAVA_HOME="${d%/}"; done
fi
JAVAC="${JAVA_HOME:+$JAVA_HOME/bin/}javac"
JAVA="${JAVA_HOME:+$JAVA_HOME/bin/}java"
PURE="Params FaveEngine TsuruEngine FSynEngine Voicebank Sde Sdp PitchCurve UiMath \
History NoteLayout SjisZip Lyrics Envelope ToolMath Ust OtoEstimator \
RecentProjects ReleaseNotes ZoomMath Experimental RandomNotes AutoSave \
Midi Playback NoteOps Fx Omakase PitchPatterns Onnx Enunu Beta LineUnu SimpleEnunu Beta2 LyricsConvert Mixer Ustx Notice UpdateCheck SynSpace GeminiCompose AiPitch"
FILES=""
for c in $PURE; do FILES="$FILES src/jp/kurowa/syndroid/$c.java"; done
mkdir -p build/test-classes
"$JAVAC" -encoding UTF-8 -d build/test-classes $FILES test/TestMain.java
"$JAVA" -Xmx192m -cp build/test-classes TestMain samples/*.sde "$@"
