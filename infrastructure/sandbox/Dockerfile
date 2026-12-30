# Pinned by both tag and multi-arch OCI index digest (Maven 3.9.16, Eclipse Temurin JDK 25, Alpine Linux).
# NOTE: This Dockerfile alone does NOT enforce runtime restrictions (--network=none, --cpus, --memory,
# --pids-limit, --cap-drop=ALL, --security-opt=no-new-privileges:true, --read-only, --tmpfs, etc.).
# Those controls MUST be supplied by the caller at `docker run` time; see README.md.
FROM maven:3.9.16-eclipse-temurin-25-alpine@sha256:781f1da87cd3d142e66e47cc149c4582a652fb7f574648206d1e956170c0dc90

RUN addgroup -g 1000 -S sandbox \
    && adduser -u 1000 -G sandbox -h /home/sandbox -s /sbin/nologin -D sandbox \
    && mkdir -p /workspace /home/sandbox/.m2/repository \
    && chown -R sandbox:sandbox /workspace /home/sandbox

COPY run-tests.sh /usr/local/bin/run-tests.sh
# Strip CRLF defensively in case the file is checked out with Windows line endings, then lock read/execute only.
RUN sed -i 's/\r$//' /usr/local/bin/run-tests.sh \
    && chown root:root /usr/local/bin/run-tests.sh \
    && chmod 0555 /usr/local/bin/run-tests.sh

ENV HOME=/home/sandbox \
    MAVEN_USER_HOME=/home/sandbox/.m2 \
    MAVEN_CONFIG=/home/sandbox/.m2 \
    MAVEN_OPTS="-Xmx512m -XX:+UseSerialGC -Djava.io.tmpdir=/tmp" \
    MAVEN_OFFLINE=true

WORKDIR /workspace
USER 1000:1000

ENTRYPOINT ["/usr/local/bin/run-tests.sh"]
