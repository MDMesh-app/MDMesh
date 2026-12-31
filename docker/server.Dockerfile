# Control-plane image: build the WAR (Maven, JDK 17), drop it into Tomcat 9.
# Runtime config (DB, base.url, secrets) is generated from environment by entrypoint.sh, so the
# same image serves any deployment. JDK 17 is required — dependencies (e.g. activemq-broker) ship
# Java-11+ bytecode, so Java 8 fails to both compile and run.

# A Maven repository to start from, empty unless the build passes one (CI: --build-context m2=DIR, the repository its
# `maven` job filled for these poms, so that no image build downloads from Maven Central). Only the build stage uses it.
# COPY, not RUN --mount: setup.sh's Docker may not have BuildKit.
FROM scratch AS m2

# Pinned by digest (Dependabot bumps it): the Maven version picks the default plugin versions, so the same poms resolve
# the same artifacts, and CI's repository for them stays complete. T0's 429 retry test runs this image too.
FROM maven:3.10.2-eclipse-temurin-27@sha256:f290c21ed5f807f94c4d9cb4bfd7d73fa2be3b3905ee508130352935eea0e23f AS build
COPY --from=m2 / /root/.m2/repository/
# Extra Maven arguments, none by default. CI passes -o (offline): the build then fails, rather than downloads, when its
# repository lacks anything.
ARG MVN_ARGS=""
WORKDIR /src
COPY pom.xml ./
# Maven's settings for every build from the repository root: more retries when Maven Central answers 429 (#257), and
# 2 minutes, not 30, before a download that stops sending fails.
COPY .mvn ./.mvn
COPY common ./common
COPY jwt ./jwt
COPY notification ./notification
COPY plugins ./plugins
COPY server ./server
COPY install ./install
# The licence files the WAR carries in META-INF, and the allowlist its licence check reads (docs/licenses/policy.md).
COPY LICENSE NOTICE ./
COPY docs/licenses ./docs/licenses
RUN cp server/build.properties.example server/build.properties || true
RUN mvn -q -B -DskipTests $MVN_ARGS package

# Pinned by digest (Dependabot bumps it), so a release ships the base it was tested on. Its amd64 image has JDK 17.0.21.1,
# with the fix for CVE-2026-114938 (OpenJDK); its arm64 image still has 17.0.21, where the bug can't run (it is x86_64-only).
# install/tomcat-setenv.sh turns the affected code off on either, and release.yml checks the built image
# (scripts/server-jvm-check.sh).
FROM tomcat:9.0.125-jdk17-temurin@sha256:8566b760c10d4319aacf1622d63a9a5fbc732710cabccf8fabb3f5586fc96483
RUN rm -rf /usr/local/tomcat/webapps/*
COPY --from=build /src/server/target/launcher.war /usr/local/tomcat/webapps/ROOT.war
# MDMesh's licence, NOTICE (with the source offer for the image's GPL software) and the WAR's third-party list.
COPY --from=build /src/LICENSE /src/NOTICE /src/server/target/licenses/META-INF/THIRD-PARTY.txt /usr/share/doc/mdmesh/
# App base directory (data, plugins, email templates). /opt/mdmesh should be a volume
# so uploaded files + the hosted agent APK survive container recreation.
RUN mkdir -p /opt/mdmesh/files /opt/mdmesh/plugins \
 && groupadd -r mdmesh && useradd -r -g mdmesh -d /opt/mdmesh -s /usr/sbin/nologin mdmesh
COPY install/emails /opt/mdmesh/emails
COPY docker/entrypoint.sh /entrypoint.sh
COPY install/tomcat-setenv.sh /usr/local/tomcat/bin/setenv.sh
# Tomcat's error pages leave out its version, as in a native install; the grep fails the build if the edit didn't land.
COPY install/tomcat-server.sed /tmp/tomcat-server.sed
RUN sed -i -E -z -f /tmp/tomcat-server.sed /usr/local/tomcat/conf/server.xml && rm /tmp/tomcat-server.sed \
 && grep -q 'ErrorReportValve" showServerInfo="false"' /usr/local/tomcat/conf/server.xml
RUN chmod +x /entrypoint.sh
# NOTE: full uploaded-APK metadata parsing uses `aapt`; install android build-tools aapt into the
# image for the richest parse (the Java apk-parser fallback covers basic package/version otherwise).
EXPOSE 8080
ENTRYPOINT ["/entrypoint.sh"]
