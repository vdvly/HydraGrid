#!/usr/bin/env bash
# Builds HydraGrid and runs the automated tests. Plain JDK only: the tiny runner is in test/hydragrid/test/.
# Usage: ./test.sh                 all test classes
#        ./test.sh Golden Job      only classes whose name contains one of the words
# Each test class runs in its own JVM. The integration tests start real master/worker JVMs on
# localhost ports 1099, 1100 and 5000, so stop run-local.sh before running them.
set -euo pipefail
cd "$(dirname "$0")"

./build.sh
rm -rf out-test
mkdir -p out-test
javac --release 17 -Xlint:all -Werror -cp out -d out-test $(find test -name '*.java')

# Java on Windows (Git Bash) separates classpath entries with ';', everywhere else with ':'.
case "$(uname -s)" in MINGW*|MSYS*|CYGWIN*) SEP=';' ;; *) SEP=':' ;; esac

mapfile -t CLASSES < <(cd test && find . -name '*Test.java' -not -path './hydragrid/test/*' | sed 's|^\./||; s|\.java$||; s|/|.|g' | sort)
failed=()
ran=0
for cls in "${CLASSES[@]}"; do
  if (( $# > 0 )); then
    match=no
    for word in "$@"; do [[ "$cls" == *"$word"* ]] && match=yes; done
    [[ $match == yes ]] || continue
  fi
  echo "=== $cls"
  ran=$((ran + 1))
  java -cp "out${SEP}out-test" hydragrid.test.TestRunner "$cls" || failed+=("$cls")
done

(( ran > 0 )) || { echo "test.sh: no test class matches: $*" >&2; exit 1; }
if (( ${#failed[@]} > 0 )); then
  echo "TESTS FAILED in: ${failed[*]}"
  exit 1
fi
echo "ALL TESTS PASSED ($ran test classes)"
