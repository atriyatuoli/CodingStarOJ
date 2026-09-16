FROM eclipse-temurin:17-jdk-alpine

COPY assets/apks/ /tmp/apks/
RUN apk add --no-network /tmp/apks/*.apk \
    && rm -rf /tmp/apks

COPY assets/jdk21.tar.gz /tmp/jdk21.tar.gz
COPY sandbox-runner.c /tmp/sandbox-runner.c
RUN rm -rf /opt/java/openjdk \
    && mkdir -p /opt/java/openjdk \
    && tar -xzf /tmp/jdk21.tar.gz -C /opt/java/openjdk --strip-components=1 \
    && rm /tmp/jdk21.tar.gz \
    && addgroup -g 10001 -S compiler \
    && adduser -u 10001 -S -D -H -G compiler -s /sbin/nologin compiler \
    && addgroup -g 10002 -S runner \
    && adduser -u 10002 -S -D -H -G runner -s /sbin/nologin runner \
    && gcc -O2 -static -Wall -Wextra -o /usr/local/bin/codingstar-sandbox /tmp/sandbox-runner.c \
    && rm /tmp/sandbox-runner.c \
    && chmod 0555 /usr/local/bin/codingstar-sandbox \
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
