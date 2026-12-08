#!/usr/bin/env bash
# The repository's .mvn/maven.config against a Maven Central that answers 429 Too Many Requests: a stub repository on
# 127.0.0.1 answers 429 once more than Maven's default retries (3), then serves the file. A tiny project
# that needs one artifact from it builds with the repository's .mvn and fails without it, so the test shows both that
# the stub throttles hard enough and that the config is what gets the build through.
#
# Usage: tests/maven-retry/run.sh
#   MAVEN_RETRY_TEST_MVN_DIR=<dir>  test another .mvn directory (to check that the test catches a broken one)
#
# Needs bash and Apache's Maven 3.9 or later, whose native HTTP transport reads these settings (Maven 3.9's Resolver 1
# under aether.connector.http.*, Maven 3.10's Resolver 2 under aether.transport.http.*); the stub runs on Maven's JDK.
# The Wagon transport (Maven 3.8, and Debian's packaged Maven 3.9) ignores them, and the test fails there. No network
# beyond 127.0.0.1, no root. Everything happens in a temporary directory. Maven's retry interval (5 s, then 10 s, ...)
# is cut to 50 ms on the command line so the test is quick; the retry count comes from .mvn alone.
set -euo pipefail
unset CDPATH
ROOT=$(cd -P -- "$(dirname -- "$0")/../.." && pwd)
MVN_DIR=${MAVEN_RETRY_TEST_MVN_DIR:-$ROOT/.mvn}
THROTTLE=4   # 429s before the stub serves the artifact: one more than Maven's default retry count
export LC_ALL=C

v=$(mvn -B -v 2>/dev/null | sed -n 's/^Apache Maven \([0-9]*\.[0-9]*\).*/\1/p' | head -n1)
case "$v" in
  3.[0-8]|"") echo "Maven retry test: needs Maven 3.9 or later (found '${v:-none}')" >&2; exit 1 ;;
esac

WORK=$(mktemp -d)
STUB_PID=
cleanup() { [ -z "$STUB_PID" ] || kill "$STUB_PID" 2>/dev/null || true; rm -rf -- "$WORK"; }
trap cleanup EXIT
FAILS=0
fail() { FAILS=$((FAILS + 1)); printf 'FAIL [%s]: %s\n' "$CASE" "$*" >&2; }

# The stub repository: one artifact, org.mdmesh.test:probe:1.0 (an empty jar, its pom, their SHA-1s).
A=$WORK/remote/org/mdmesh/test/probe/1.0
mkdir -p "$A"
cat > "$A/probe-1.0.pom" <<'EOF'
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <groupId>org.mdmesh.test</groupId>
  <artifactId>probe</artifactId>
  <version>1.0</version>
</project>
EOF
JAVA_BIN=${JAVA_HOME:+$JAVA_HOME/bin/}   # the JDK Maven runs on
mkdir "$WORK/empty"
"${JAVA_BIN}jar" cf "$A/probe-1.0.jar" -C "$WORK/empty" .
for f in "$A"/*; do sha1sum "$f" | cut -d' ' -f1 > "$f.sha1"; done

# Answers 429 (no Retry-After, as Central's did) to the first THROTTLE GETs of each throttled path, then serves files
# from the remote directory. Logs "<status> <path>" per GET; writes its port once it listens.
cat > "$WORK/Stub.java" <<'EOF'
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.file.*;
import java.util.Map;
import java.util.concurrent.*;

public class Stub {
    public static void main(String[] args) throws Exception {
        Path root = Paths.get(args[0]).toAbsolutePath(), portFile = Paths.get(args[1]), log = Paths.get(args[2]);
        int throttle = Integer.parseInt(args[3]);
        Map<String, Integer> seen = new ConcurrentHashMap<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            int status;
            byte[] body = new byte[0];
            if (!exchange.getRequestMethod().equals("GET")) {
                status = 501;
            } else {
                Path file = root.resolve(path.substring(1)).normalize();
                if (path.endsWith("/probe-1.0.pom") && seen.merge(path, 1, Integer::sum) <= throttle) {
                    status = 429;
                    body = "Too Many Requests".getBytes();
                } else if (file.startsWith(root) && Files.isRegularFile(file)) {
                    status = 200;
                    body = Files.readAllBytes(file);
                } else {
                    status = 404;
                }
                synchronized (Stub.class) {
                    Files.write(log, (status + " " + path + "\n").getBytes(), StandardOpenOption.APPEND);
                }
            }
            exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.setExecutor(Executors.newCachedThreadPool());
        server.start();
        Path tmp = Paths.get(args[1] + ".tmp");
        Files.write(tmp, String.valueOf(server.getAddress().getPort()).getBytes());
        Files.move(tmp, portFile, StandardCopyOption.ATOMIC_MOVE);
    }
}
EOF

# run_case NAME MVN_DIR: a fresh stub and local repository; a project that needs the probe as a build extension (Maven
# resolves it when it loads the project), built with MVN_DIR as its .mvn ("none": no .mvn). Sets RC and REQS.
run_case() {
  CASE=$1
  local dir=$WORK/$1 i
  mkdir -p "$dir/project"
  [ "$2" = none ] || cp -R "$2" "$dir/project/.mvn"
  cat > "$dir/project/pom.xml" <<'EOF'
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <groupId>org.mdmesh.test</groupId>
  <artifactId>retry-test</artifactId>
  <version>1.0</version>
  <packaging>pom</packaging>
  <build>
    <extensions>
      <extension><groupId>org.mdmesh.test</groupId><artifactId>probe</artifactId><version>1.0</version></extension>
    </extensions>
  </build>
</project>
EOF
  : > "$dir/requests"
  "${JAVA_BIN}java" "$WORK/Stub.java" "$WORK/remote" "$dir/port" "$dir/requests" "$THROTTLE" &
  STUB_PID=$!
  for i in $(seq 300); do [ -s "$dir/port" ] && break; sleep 0.1; done
  [ -s "$dir/port" ] || { echo "Maven retry test: the stub repository did not start" >&2; exit 1; }
  cat > "$dir/settings.xml" <<EOF
<settings xmlns="http://maven.apache.org/SETTINGS/1.0.0">
  <mirrors>
    <mirror><id>stub</id><mirrorOf>*</mirrorOf><url>http://127.0.0.1:$(cat "$dir/port")/</url></mirror>
  </mirrors>
</settings>
EOF
  RC=0
  (cd "$dir/project" && mvn -B -s "$dir/settings.xml" -Dmaven.repo.local="$dir/repository" \
      -Daether.connector.http.retryHandler.interval=50 -Daether.transport.http.retryHandler.interval=50 validate) > "$dir/log" 2>&1 || RC=$?
  kill "$STUB_PID" 2>/dev/null || true
  local stub_rc=0; wait "$STUB_PID" 2>/dev/null || stub_rc=$?; STUB_PID=
  [ "$stub_rc" = 143 ] || fail "the stub repository stopped during the build (exit $stub_rc, not our SIGTERM)"
  REQS=$(grep -c ' /org/mdmesh/test/probe/1.0/probe-1.0.pom$' "$dir/requests" || true)
}
show_log() { [ "$FAILS" = "$1" ] || sed 's/^/    | /' "$WORK/$CASE/log" >&2; }

# 1. Without .mvn, Maven's defaults give up while the stub still throttles: the test's 429s are enough to fail a build.
f0=$FAILS; run_case defaults none
[ "$RC" != 0 ] || fail "the build passed on Maven's defaults: the stub doesn't throttle hard enough to test anything"
[ "$REQS" = "$THROTTLE" ] || fail "the stub saw $REQS requests for the pom, want $THROTTLE (all 429s: Maven tried, then retried 3 times)"
show_log "$f0"

# 2. With the repository's .mvn, Maven keeps retrying past the 429s and the build passes.
f0=$FAILS; run_case repository "$MVN_DIR"
[ "$RC" = 0 ] || fail "the build failed (exit $RC)"
[ "$REQS" = $((THROTTLE + 1)) ] || fail "the stub saw $REQS requests for the pom, want $((THROTTLE + 1)) ($THROTTLE 429s, then the file)"
[ -s "$WORK/$CASE/repository/org/mdmesh/test/probe/1.0/probe-1.0.jar" ] || fail "the artifact didn't reach the local repository"
show_log "$f0"

CASE=total
if [ "$FAILS" != 0 ]; then echo "Maven retry: $FAILS failure(s)" >&2; exit 1; fi
echo "Maven retry: a build gets through $THROTTLE 429s with .mvn, and fails on Maven's defaults"
