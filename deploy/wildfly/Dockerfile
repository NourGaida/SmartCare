# SmartCare WildFly image: native HTTPS (Undertow + Elytron), HSTS and security headers,
# HTTP->HTTPS redirect, ACME challenge path and a private IAM introspection path.
# Build from the repository root:  docker build -f deploy/wildfly/Dockerfile .
ARG WILDFLY_IMAGE=quay.io/wildfly/wildfly:42.0.0.Final-jdk25
FROM ${WILDFLY_IMAGE}

USER root
RUN mkdir -p /opt/smartcare/tls /opt/smartcare/acme/.well-known/acme-challenge \
 && chown -R jboss:root /opt/smartcare && chmod -R g=u /opt/smartcare
USER jboss

COPY --chown=jboss:root deploy/wildfly/smartcare-native.cli /tmp/smartcare-native.cli
# The placeholder only satisfies expression validation in the embedded server; the
# configuration keeps ${env.SMARTCARE_KEYSTORE_PASSWORD} and resolves it at runtime.
RUN SMARTCARE_KEYSTORE_PASSWORD=build-time-placeholder \
    /opt/jboss/wildfly/bin/jboss-cli.sh --file=/tmp/smartcare-native.cli \
 && rm -rf /tmp/smartcare-native.cli \
           /opt/jboss/wildfly/standalone/configuration/standalone_xml_history \
           /opt/jboss/wildfly/standalone/log/* \
 && grep -q 'smartcareSSC' /opt/jboss/wildfly/standalone/configuration/standalone.xml

COPY --chown=jboss:root --chmod=0755 deploy/wildfly/entrypoint.sh /opt/smartcare/entrypoint.sh

ENV SMARTCARE_KEYSTORE_PATH=/opt/smartcare/tls/keystore.p12 \
    SMARTCARE_ACME_WEBROOT=/opt/smartcare/acme \
    SMARTCARE_SESSION_SECURE=true \
    MQTT_TOPIC=smartcare/v1/raw/#

EXPOSE 8080 8443
ENTRYPOINT ["/opt/smartcare/entrypoint.sh"]
# Public listeners on all interfaces; the management interface stays on 127.0.0.1.
CMD ["/opt/jboss/wildfly/bin/standalone.sh", "-b", "0.0.0.0"]
