# SmartCare WildFly image, one image for both JVMs (ADR-0017). SMARTCARE_ROLE picks the
# configuration at start-up:
#   edge  native HTTPS (Undertow + Elytron), HSTS and security headers, HTTP->HTTPS redirect,
#         ACME challenge path, the API WAR, and a reverse proxy for /iam to the IAM JVM
#   iam   no TLS, no published port: 8080 for browser traffic through the edge, 8081 for
#         session introspection by the API JVM
# Both configurations are written at build time from base.cli + <role>.cli, so both JVMs run
# the same bits. Build from the repository root:  docker build -f deploy/wildfly/Dockerfile .
# The base image is pinned by digest in deploy/versions.env (Temurin 25, HotSpot).
ARG WILDFLY_IMAGE=quay.io/wildfly/wildfly:42.0.1.Final-jdk25@sha256:45c931977da6caa8737508b2dbd83df2c6011a08b0e3b9ae43b1e9b7e70d9ae7
FROM ${WILDFLY_IMAGE}

USER root
RUN mkdir -p /opt/smartcare/tls /opt/smartcare/acme/.well-known/acme-challenge /opt/smartcare/secrets \
 && chown -R jboss:root /opt/smartcare && chmod -R g=u /opt/smartcare
USER jboss

COPY --chown=jboss:root deploy/wildfly/base.cli deploy/wildfly/edge.cli deploy/wildfly/iam.cli /tmp/smartcare-cli/
# The placeholder only satisfies expression validation in the embedded server; the edge
# configuration keeps ${env.SMARTCARE_KEYSTORE_PASSWORD} and resolves it at runtime.
RUN set -eu; config=/opt/jboss/wildfly/standalone/configuration; \
    for role in edge iam; do \
      cp "$config/standalone.xml" "$config/standalone-$role.xml"; \
      { echo "embed-server --server-config=standalone-$role.xml --std-out=discard"; echo batch; \
        cat /tmp/smartcare-cli/base.cli "/tmp/smartcare-cli/$role.cli"; \
        echo run-batch; echo stop-embedded-server; } > "/tmp/smartcare-cli/run-$role.cli"; \
      SMARTCARE_KEYSTORE_PASSWORD=build-time-placeholder \
        /opt/jboss/wildfly/bin/jboss-cli.sh --file="/tmp/smartcare-cli/run-$role.cli"; \
    done; \
    grep -q 'smartcareSSC' "$config/standalone-edge.xml"; \
    grep -q 'iam-proxy' "$config/standalone-edge.xml"; \
    grep -q 'iam-internal' "$config/standalone-iam.xml"; \
    if grep -q 'smartcareSSC\|https-listener' "$config/standalone-iam.xml"; then \
      echo "standalone-iam.xml must not configure TLS" >&2; exit 1; \
    fi; \
    rm -rf /tmp/smartcare-cli "$config/standalone_xml_history" /opt/jboss/wildfly/standalone/log/*

COPY --chown=jboss:root --chmod=0755 deploy/wildfly/entrypoint.sh /opt/smartcare/entrypoint.sh

ENV SMARTCARE_KEYSTORE_PATH=/opt/smartcare/tls/keystore.p12 \
    SMARTCARE_ACME_WEBROOT=/opt/smartcare/acme \
    SMARTCARE_SESSION_SECURE=true \
    MQTT_TOPIC=smartcare/v1/raw/#

EXPOSE 8080 8081 8443
ENTRYPOINT ["/opt/smartcare/entrypoint.sh"]
# Listeners on all interfaces of the container; the management interface stays on 127.0.0.1.
# The entrypoint appends --server-config=standalone-<role>.xml.
CMD ["/opt/jboss/wildfly/bin/standalone.sh", "-b", "0.0.0.0"]
