FROM ghcr.io/shopify/toxiproxy:2.13.0 AS toxiproxy
COPY toxiproxy/proxies.json /etc/toxiproxy/proxies.json

FROM ghcr.io/shopify/toxiproxy:2.13.0 AS toxiproxy-local
COPY toxiproxy/proxies.local.json /etc/toxiproxy/proxies.json

FROM prom/alertmanager:v0.28.1 AS alertmanager
COPY alertmanager/alertmanager.yml /etc/alertmanager/alertmanager.yml

FROM grafana/loki:3.5.3 AS loki
COPY loki/loki.yaml /etc/loki/config.yaml

FROM grafana/alloy:v1.10.2 AS alloy
COPY alloy/config.alloy /etc/alloy/config.alloy

FROM prom/prometheus:v3.5.0 AS prometheus
COPY prometheus/*.yml /etc/prometheus/

FROM prometheus AS prometheus-local
COPY prometheus/prometheus.local.yml /etc/prometheus/prometheus.yml

FROM otel/opentelemetry-collector-contrib:0.132.0 AS otel-collector
COPY otel/otel-collector.yaml /etc/otelcol/config.yaml

FROM grafana/tempo:2.8.2 AS tempo
COPY tempo/tempo.yaml /etc/tempo.yaml

FROM grafana/grafana:12.1.0 AS grafana
COPY grafana/provisioning /etc/grafana/provisioning

FROM quay.io/keycloak/keycloak:26.3.2 AS keycloak
RUN mkdir -p /opt/keycloak/data/h2 && touch /opt/keycloak/data/h2/.keep
COPY --chown=1000:0 keycloak/footballscore-realm.json /opt/keycloak/data/import/footballscore-realm.json
