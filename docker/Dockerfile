# jodoo - pure JDK 17 Odoo-style server
# Build context: the jodoo/ root, not docker/.
#   docker build -f docker/Dockerfile -t jodoo:local .
#
# The runtime image contains no javac and no Python: the Java sources are
# compiled in the builder stage, and the PostgreSQL JDBC driver is bundled
# solely to enable JdbcStore and pg_notify registry wakeups when requested.

FROM eclipse-temurin:17-jdk AS builder
WORKDIR /build
COPY src/ ./src/
COPY addons/ ./addons/
COPY host/ ./host/
RUN javac -d /build/out $(find src -name '*.java') \
    && (cd src && find . -type f ! -name '*.java' | while IFS= read -r f; do \
         mkdir -p "/build/out/$(dirname "$f")"; cp "$f" "/build/out/$f"; \
       done) \
    && (cd addons && find . -type f | while IFS= read -r f; do \
         mkdir -p "/build/out/addons/$(dirname "$f")"; cp "$f" "/build/out/addons/$f"; \
       done) \
    && (ADDON_JAVA=$(find addons -name '*.java' -type f); \
        if [ -n "$ADDON_JAVA" ]; then javac -d /build/out -cp /build/out $ADDON_JAVA; fi) \
    && javac -d /build/out -cp /build/out host/*.java

FROM eclipse-temurin:17-jre
ARG PGJDBC_VERSION=42.7.4
# Update together with PGJDBC_VERSION when upgrading the driver.
ARG PGJDBC_SHA256=188976721ead8e8627eb6d8389d500dccc0c9bebd885268a3047180274a6031e

# curl is required by the compose healthcheck; ca-certificates validates the driver download.
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl ca-certificates \
    && rm -rf /var/lib/apt/lists/* \
    && mkdir -p /opt/jodoo/lib /opt/jodoo/data \
    && curl -fsSL "https://repo1.maven.org/maven2/org/postgresql/postgresql/${PGJDBC_VERSION}/postgresql-${PGJDBC_VERSION}.jar" \
       -o /opt/jodoo/lib/postgresql.jar \
    && echo "${PGJDBC_SHA256}  /opt/jodoo/lib/postgresql.jar" | sha256sum -c - \
    && groupadd --system --gid 10001 jodoo \
    && useradd --system --uid 10001 --gid jodoo --home-dir /opt/jodoo --shell /usr/sbin/nologin jodoo

WORKDIR /opt/jodoo
COPY --from=builder /build/out ./out
RUN chown -R jodoo:jodoo /opt/jodoo

ENV JODOO_SERVER_HOST=0.0.0.0 \
    JODOO_SERVER_PORT=8069

USER 10001:10001
EXPOSE 8069

# The wildcard classpath picks up the bundled PostgreSQL JDBC driver at runtime.
ENTRYPOINT ["java", "-cp", "/opt/jodoo/out:/opt/jodoo/lib/*", "jodoo.host.JodooServerMain"]
