ARG TOOLCHAIN_IMAGE=toolchain
FROM alpine:3.23@sha256:469c9ea410b9215eaee7976ba6c0639039b444be8e5d638f7abbada189971eb2 AS toolchain

ENV JAVA_HOME=/opt/java/openjdk
ENV PATH="/opt/java/openjdk/bin:${PATH}"

COPY assets/apks/ /tmp/apks/
RUN apk add --no-network /tmp/apks/*.apk \
    && rm -rf /tmp/apks

COPY assets/jdk21.tar.gz /tmp/jdk21.tar.gz
RUN rm -rf /opt/java/openjdk \
    && mkdir -p /opt/java/openjdk \
    && tar -xzf /tmp/jdk21.tar.gz -C /opt/java/openjdk --strip-components=1 \
    && rm /tmp/jdk21.tar.gz \
    && addgroup -g 10001 -S compiler \
    && adduser -u 10001 -S -D -H -G compiler -s /sbin/nologin compiler \
    && addgroup -g 10002 -S runner \
    && adduser -u 10002 -S -D -H -G runner -s /sbin/nologin runner \
    && mkdir -p /sandbox /work \
    && chmod 0755 /sandbox \
    && chmod 1777 /work \
    && java -version \
    && javac -version \
    && g++ --version \
    && bash --version \
    && timeout --version \
    && /usr/bin/time -f 'elapsed_seconds=%e\nmax_rss_kb=%M' true

WORKDIR /work

FROM ${TOOLCHAIN_IMAGE}
# Rebuild the supervisor even when using an existing toolchain image.
COPY sandbox-runner.c /tmp/sandbox-runner.c
RUN gcc -O2 -static -Wall -Wextra -o /usr/local/bin/codingstar-sandbox /tmp/sandbox-runner.c \
    && rm /tmp/sandbox-runner.c \
    && chmod 0555 /usr/local/bin/codingstar-sandbox
COPY assets/python-apks/ /tmp/python-apks/
COPY python-apks.sha256 /tmp/python-apks/
RUN cd /tmp/python-apks \
    && sha256sum -c python-apks.sha256 \
    && apk add --no-network $(awk '{print "./" $2}' python-apks.sha256) \
    && cd /work && rm -rf /tmp/python-apks \
    && /usr/bin/python3 -I -B -c 'import sys; assert sys.implementation.name == "cpython" and sys.version_info[:3] == (3, 12, 16)' \
    && gcc --version && g++ --version && java -version && javac -version

COPY seal-runner.sh /tmp/seal-runner.sh
RUN sh /tmp/seal-runner.sh && rm /tmp/seal-runner.sh
LABEL codingstaroj.case-reuse="1"
