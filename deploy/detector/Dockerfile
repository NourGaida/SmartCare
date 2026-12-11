# Python workers: the rule detector (default command), the ML shadow API and consumer,
# and the MQTT simulator for demos. Build from the repository root.
ARG PYTHON_IMAGE=python:3.13.18-slim-trixie@sha256:168d3a5d10f2152f8e8d77b6843ac82c22a846cfefeef7afdf9aa630404e82a7
FROM ${PYTHON_IMAGE}

ARG WITH_ML=false
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1 PYTHONPATH=/app
RUN useradd --system --uid 10001 --home-dir /app smartcare
WORKDIR /app

COPY iot/simulator/requirements.txt /tmp/requirements-workers.txt
COPY iot/mlops/requirements-test.txt /tmp/requirements-ml.txt
RUN pip install --no-cache-dir -r /tmp/requirements-workers.txt \
 && if [ "$WITH_ML" = "true" ]; then \
      grep -v -E '^(pytest|httpx2)==' /tmp/requirements-ml.txt > /tmp/requirements-ml-runtime.txt \
      && pip install --no-cache-dir -r /tmp/requirements-ml-runtime.txt; \
    fi \
 && rm -f /tmp/requirements-*.txt

# Apply available Debian fixes and keep the Python installer out of the runtime.
RUN apt-get update \
 && apt-get install -y --no-install-recommends --only-upgrade \
      libc-bin libc6 libssl3t64 libzstd1 openssl openssl-provider-legacy \
 && rm -rf /var/lib/apt/lists/* \
 && python -m pip check \
 && python -m pip uninstall --yes pip \
 && rm -rf /usr/local/lib/python3.13/ensurepip

COPY --chown=root:root iot/detection/*.py /app/iot/detection/
COPY --chown=root:root iot/simulator/simulator.py /app/iot/simulator/simulator.py
COPY --chown=root:root iot/mlops/api /app/iot/mlops/api
COPY --chown=root:root iot/mlops/features.py /app/iot/mlops/features.py
COPY --chown=root:root iot/mlops/model_artifacts.py /app/iot/mlops/model_artifacts.py
COPY --chown=root:root iot/mlops/observability.py /app/iot/mlops/observability.py
COPY --chown=root:root iot/mlops/models/bidmc /app/iot/mlops/models/bidmc

USER smartcare
ENV SMARTCARE_DETECTOR_LOCK=/tmp/smartcare-duration-detector.lock
WORKDIR /app/iot/detection
CMD ["python", "-u", "mqtt_detector.py"]
