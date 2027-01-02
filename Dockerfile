# Apache Maven for both stages: the build stage builds this application with it,
# the runtime stage offers it to the build-validation agents (which also build
# this project, so it must satisfy the pom's requireMavenVersion). The binary
# distribution from Maven Central, pinned by its SHA-512 (the .sha512 file next to
# it). When bumping MAVEN_VERSION, update MAVEN_SHA512 from
# https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/<version>/apache-maven-<version>-bin.tar.gz.sha512
ARG MAVEN_VERSION=3.10.3
ARG MAVEN_SHA512=7d3df2acfb4fd2a6e0e2bd19509e336484cc7c205e6c26bdba4cf5656a6513ee64d97e8de0350eb484b8e905c9b4b0058b9a14086293fed788599b593a3c16ff

# --- Build stage ---
#
# Pinned to $BUILDPLATFORM: the artifact we produce is a plain JVM jar and is
# therefore architecture independent, so there is no point in running Maven
# under QEMU emulation when cross-building the linux/arm64 image. On a native
# arm64 builder $BUILDPLATFORM already *is* linux/arm64, so nothing changes.
FROM --platform=$BUILDPLATFORM eclipse-temurin:25-jdk-alpine AS build

WORKDIR /app

# Cache Maven dependencies in a separate layer. The application SBOM
# (target/classes/META-INF/sbom/application.cdx.json) is generated here too: it
# depends only on pom.xml, and cyclonedx-maven-plugin needs online mode.
# go-offline skips the compiler's annotationProcessorPaths, so the JPA metamodel
# generator (hibernate-processor, same version as Hibernate) is fetched explicitly.
# Remove that fetch once maven-dependency-plugin 3.12.0+ is in use: from 3.12.0
# go-offline resolves annotationProcessorPaths itself (MDEP-907,
# https://github.com/apache/maven-dependency-plugin/pull/1792).
ARG MAVEN_VERSION
ARG MAVEN_SHA512
RUN set -eux; \
    wget -q -O /tmp/maven.tar.gz \
        "https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/${MAVEN_VERSION}/apache-maven-${MAVEN_VERSION}-bin.tar.gz"; \
    echo "${MAVEN_SHA512}  /tmp/maven.tar.gz" | sha512sum -c -; \
    mkdir -p /opt/maven; \
    tar -xzf /tmp/maven.tar.gz -C /opt/maven --strip-components=1; \
    rm /tmp/maven.tar.gz; \
    ln -s /opt/maven/bin/mvn /usr/local/bin/mvn; \
    mvn --version

COPY pom.xml .
RUN mvn dependency:go-offline generate-resources -B && \
    mvn dependency:get -B -Dartifact=org.hibernate.orm:hibernate-processor:$(mvn help:evaluate -q -DforceStdout -Dexpression=hibernate.version)

# Build the application (source changes don't bust the dependency cache).
# No `clean`: it would delete the SBOM generated above (the offline build below
# skips cyclonedx-maven-plugin with a warning).
COPY src ./src
RUN mvn package -DskipTests -o

# --- Application SBOM ---
#
# CI exports this stage (`--target app-sbom`) without pulling the runtime image
# (see .github/scripts/image-sbom.sh). Must stay before the runtime stage, the default target.
FROM scratch AS app-sbom
COPY --from=build /app/target/classes/META-INF/sbom/application.cdx.json /application.cdx.json

# --- Runtime image ---
#
# We use Ubuntu Noble (24.04 LTS, glibc) here — NOT Alpine — because the
# PR-workflow E2E test runners (Playwright + Cypress) ship browser binaries
# that are dynamically linked against glibc and do not work on musl-based
# distros. Noble also gives us a newer toolchain (gcc 13, Python 3.12, …)
# than the previous Jammy base.
#
# This stage is built for the *target* platform. Both linux/amd64 and
# linux/arm64 are supported; see the k6 step below for the only toolchain
# component that needs an architecture-specific install path.
#
# The JDK variant, not the JRE: the build-validation agents and the unit-test
# workflow run `mvn compile` / `mvn test` in this image, which need javac.
FROM eclipse-temurin:25-jdk-noble

# Provided automatically by BuildKit ("amd64" / "arm64"), but has to be
# re-declared inside the stage to be consumable by RUN instructions.
ARG TARGETARCH

ENV DEBIAN_FRONTEND=noninteractive \
    PIP_BREAK_SYSTEM_PACKAGES=1 \
    PIP_DISABLE_PIP_VERSION_CHECK=1 \
    PIP_NO_CACHE_DIR=1 \
    CYPRESS_CACHE_FOLDER=/home/appuser/.cache/Cypress \
    PLAYWRIGHT_BROWSERS_PATH=/home/appuser/.cache/ms-playwright \
    NPM_CONFIG_PREFIX=/usr/local \
    NODE_PATH=/usr/local/lib/node_modules \
    COREPACK_ENABLE_DOWNLOAD_PROMPT=0 \
    COREPACK_ENABLE_AUTO_PIN=0

# ---------------------------------------------------------------------------
# Base utilities + AI-agent build toolchain
# (Python, Go, C/C++, Ruby — Maven, Node.js, .NET, k6, Rust and ripgrep are
# installed below from upstream channels to get current versions and avoid
# the patchy Ubuntu repos.)
# ---------------------------------------------------------------------------
RUN set -eux; \
    apt-get clean; \
    rm -rf /var/lib/apt/lists/* /var/cache/apt/*; \
    mkdir -p /etc/apt/apt.conf.d; \
    printf 'Acquire::Retries "3";\nAcquire::http::Timeout "120";\nAcquire::https::Timeout "120";\n' > /etc/apt/apt.conf.d/99-docker; \
    apt-get update; \
    apt-get install -y --no-install-recommends \
        ca-certificates curl wget git openssh-client bash gnupg lsb-release apt-transport-https \
        unzip xz-utils tini \
        universal-ctags \
        python3 python3-pip python3-venv \
        golang-go \
        gcc g++ make cmake \
        ruby ruby-bundler \
        sudo \
        ubuntu-keyring \
        libicu74 libgssapi-krb5-2 libssl3t64 zlib1g \
    && rm -rf /var/lib/apt/lists/*

# ---------------------------------------------------------------------------
# .NET 10 LTS and .NET 11 STS SDKs
#
# Resolve the latest GA SDK patch independently for each supported major
# channel at image-build time. Release builds run without the layer cache
# (no-cache in .github/workflows/image-build.yml), so every release picks up
# the current patches, for this layer as for the APT, npm and rustup ones. The
# weekly image-sbom-test run builds uncached too, so an upstream breakage shows
# in CI before a release tries it.
# Install .NET 11 first so its shared host files are not downgraded by .NET 10.
# ---------------------------------------------------------------------------
ENV DOTNET_ROOT=/usr/share/dotnet
ENV PATH="${DOTNET_ROOT}:${PATH}"
RUN set -eux; \
    curl -fsSL https://raw.githubusercontent.com/dotnet/install-scripts/ee83f9c42135205be4e0503bd472b6f99c9b7d51/src/dotnet-install.sh -o /tmp/dotnet-install.sh; \
    echo "082f7685e156738a1b2e2ed8381a621870d4ce8e8c59278034556f05c186eb2e  /tmp/dotnet-install.sh" | sha256sum -c -; \
    bash /tmp/dotnet-install.sh \
        --channel 11.0 \
        --quality GA \
        --install-dir "${DOTNET_ROOT}" \
        --no-path; \
    bash /tmp/dotnet-install.sh \
        --channel 10.0 \
        --quality GA \
        --install-dir "${DOTNET_ROOT}" \
        --no-path \
        --skip-non-versioned-files; \
    dotnet --list-sdks; \
    dotnet --list-runtimes; \
    dotnet --list-sdks | awk \
        '$1 ~ /^10\./ { v10=1 } $1 ~ /^11\./ { v11=1 } END { exit !(v10 && v11) }'; \
    dotnet --info >/dev/null; \
    dotnet new console --framework net10.0 --output /tmp/dotnet-smoke >/dev/null; \
    dotnet build /tmp/dotnet-smoke --no-restore >/dev/null; \
    dotnet run --project /tmp/dotnet-smoke --no-build >/dev/null; \
    rm -rf /tmp/dotnet-smoke /tmp/dotnet-install.sh
# ---------------------------------------------------------------------------
# Apache Maven (version and checksum: see the ARGs at the top). Ubuntu's package
# is too old for projects that require a current Maven, this one included.
# ---------------------------------------------------------------------------
ARG MAVEN_VERSION
ARG MAVEN_SHA512
ENV MAVEN_HOME=/opt/maven
RUN set -eux; \
    curl -fsSL -o /tmp/maven.tar.gz \
        "https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/${MAVEN_VERSION}/apache-maven-${MAVEN_VERSION}-bin.tar.gz"; \
    echo "${MAVEN_SHA512}  /tmp/maven.tar.gz" | sha512sum -c -; \
    mkdir -p "${MAVEN_HOME}"; \
    tar -xzf /tmp/maven.tar.gz -C "${MAVEN_HOME}" --strip-components=1; \
    rm /tmp/maven.tar.gz; \
    ln -s "${MAVEN_HOME}/bin/mvn" /usr/local/bin/mvn; \
    JAVA_HOME=/opt/java/openjdk mvn --version; \
    /opt/java/openjdk/bin/javac -version

# ---------------------------------------------------------------------------
# Node.js 22 LTS (NodeSource) — required by Playwright, Cypress and the
# scaffolded `npx` commands the PR-workflow tools issue. Corepack ships with
# Node and is enabled below, so the coding agent can run the Yarn version a
# repository pins in `packageManager` instead of whatever Yarn the image has.
# ---------------------------------------------------------------------------
RUN set -eux; \
    apt-get clean; \
    rm -rf /var/lib/apt/lists/* /var/cache/apt/*; \
    apt-get update; \
    curl -fsSL https://deb.nodesource.com/setup_22.x | bash -; \
    apt-get install -y --no-install-recommends nodejs; \
    rm -rf /var/lib/apt/lists/*; \
    node --version; \
    npm --version; \
    corepack --version; \
    corepack enable

# ---------------------------------------------------------------------------
# Moon CLI — Moon monorepo validation binary (Moon v2+).
# Pin the CLI version so runtime images are reproducible across rebuilds.
# ---------------------------------------------------------------------------
ARG MOON_VERSION=2.5.5
RUN set -eux; \
    npm install --global "@moonrepo/cli@${MOON_VERSION}"; \
    moon --version

# ---------------------------------------------------------------------------
# k6 — used by the PR-workflow `k6` test framework.
#
# The Grafana APT repo (dl.k6.io/deb) only publishes amd64 and i386, so it
# cannot be used on arm64. There we install the official release tarball from
# GitHub instead. Keep K6_VERSION roughly in sync with what the APT repo
# currently serves for amd64 so both images ship a comparable k6.
# ---------------------------------------------------------------------------
ARG K6_VERSION=2.0.0
RUN set -eux; \
    case "${TARGETARCH}" in \
      amd64) \
        gpg -k; \
        gpg --no-default-keyring --keyring /usr/share/keyrings/k6-archive-keyring.gpg \
            --keyserver hkp://keyserver.ubuntu.com:80 --recv-keys C5AD17C747E3415A3642D57D77C6C491D6AC1D69; \
        echo "deb [signed-by=/usr/share/keyrings/k6-archive-keyring.gpg] https://dl.k6.io/deb stable main" \
            > /etc/apt/sources.list.d/k6.list; \
        apt-get update; \
        apt-get install -y --no-install-recommends k6; \
        rm -rf /var/lib/apt/lists/*; \
        ;; \
      arm64) \
        k6_dir="k6-v${K6_VERSION}-linux-arm64"; \
        curl -fsSL -o /tmp/k6.tar.gz \
            "https://github.com/grafana/k6/releases/download/v${K6_VERSION}/${k6_dir}.tar.gz"; \
        tar -xzf /tmp/k6.tar.gz -C /tmp; \
        install -m 0755 "/tmp/${k6_dir}/k6" /usr/local/bin/k6; \
        rm -rf /tmp/k6.tar.gz "/tmp/${k6_dir}"; \
        ;; \
      *) \
        echo "Unsupported TARGETARCH '${TARGETARCH}' — cannot install k6." >&2; \
        exit 1; \
        ;; \
    esac; \
    k6 version

# ---------------------------------------------------------------------------
# Python test runner used by the PR-workflow `pytest` framework.
# ---------------------------------------------------------------------------
RUN pip3 install --no-cache-dir pytest requests && \
    pytest --version

# ---------------------------------------------------------------------------
# ripgrep used by the searchtool (as known under the tool names: ripgrep, rg, grep)
#
# The official release tarball for the build architecture, pinned by the
# SHA-256 published next to it on the GitHub release. When bumping
# RIPGREP_VERSION, update both checksums from the release's .sha256 files,
# and the same version and x86_64 checksum in .github/workflows/ci.yml.
# ---------------------------------------------------------------------------
ARG RIPGREP_VERSION=16.0.0
RUN set -eux; \
    case "${TARGETARCH}" in \
      amd64) rg_arch="x86_64";  rg_sha256="165451eaf35f977c0bd6cff1fb93e4fcce0ebd87e90a4b5e976507baf50f4a03" ;; \
      arm64) rg_arch="aarch64"; rg_sha256="0b0bddcfaf42be1f3c56bf929d70defd1a2d96f2577aecbd7029a3734ddb4740" ;; \
      *) echo "Unsupported TARGETARCH '${TARGETARCH}' — cannot install ripgrep." >&2; exit 1 ;; \
    esac; \
    rg_dir="ripgrep-${RIPGREP_VERSION}-${rg_arch}-unknown-linux-gnu"; \
    curl -fsSL -o /tmp/ripgrep.tar.gz \
        "https://github.com/BurntSushi/ripgrep/releases/download/${RIPGREP_VERSION}/${rg_dir}.tar.gz"; \
    echo "${rg_sha256}  /tmp/ripgrep.tar.gz" | sha256sum -c -; \
    tar -xzf /tmp/ripgrep.tar.gz -C /usr/bin --strip-components=1 "${rg_dir}/rg"; \
    rm /tmp/ripgrep.tar.gz; \
    rg --version

# ---------------------------------------------------------------------------
# App user — UID/GID 1000 are conventional but some base images (Ubuntu 23.04+,
# certain Eclipse Temurin variants) ship a pre-existing `ubuntu` account at
# 1000:1000. Remove that placeholder before recreating our own `appuser` so
# the build does not fail with `groupadd: GID '1000' already exists`.
# ---------------------------------------------------------------------------
RUN set -eux; \
    if getent passwd 1000 >/dev/null; then \
        existing_user="$(getent passwd 1000 | cut -d: -f1)"; \
        userdel -r "$existing_user" 2>/dev/null || userdel "$existing_user"; \
    fi; \
    if getent group 1000 >/dev/null; then \
        existing_group="$(getent group 1000 | cut -d: -f1)"; \
        groupdel "$existing_group" || true; \
    fi; \
    groupadd -g 1000 appgroup; \
    useradd -m -u 1000 -g appgroup -s /bin/bash appuser; \
    mkdir -p /app /app/prompts; \
    chown -R appuser:appgroup /app /home/appuser

# ---------------------------------------------------------------------------
# execute-code sandbox identity
#
# The `execute-code` tool runs a model-written Python program, and it must not run
# as appuser — for two separate reasons: `/proc/<jvm-pid>/environ` is readable by
# same-uid processes, so the program would see every secret the app was started
# with, and appuser is the account that runs repository-supplied build scripts and
# plugins, so whatever appuser can reach, a repository can reach.
#
# The switch is sudo, provisioned by docker/install-execute-code-sandbox.sh, which
# is copied in and run below. Read that script for the detail; the shape is one
# account per slot, the pool file the JVM allocates them from, and a single rule
#
#     appuser ALL=(execute-code-10001,…) NOPASSWD: ALL
#
# with no (root) and no (ALL) runas, so the service can become a sandbox slot and
# nothing else. sudo is the only switch that can be restricted to named targets: a
# copy of setpriv carrying CAP_SETUID is one --reuid=0 away from root for whoever
# can exec it, and appuser can; runuser refuses non-root callers and su wants a
# password.
#
# One slot per running execution, so two runs never share a uid. With a single
# sandbox uid a program can read the next run's source, connect to its bridge
# socket — answered with that run's bot whitelist — and signal its process. The
# throwaway workspace is handed over by chgrp to the slot's group, which the
# service user is a member of (ProcessPythonExecutionService).
#
# What is deliberately NOT done here: no capability is set on any binary, and in
# particular not on java. A binary carrying one runs in secure-execution mode
# (AT_SECURE), where the loader ignores $ORIGIN in RUNPATH and LD_LIBRARY_PATH, so
# the launcher stops finding libjli.so and the image does not start. None is
# needed: the timeout's process-group kill cannot reach a program that has a uid
# of its own, so the service stops it the way sudo allows — as the slot, by uid
# (`sudo -u <slot> kill -KILL -- -1`), which needs no capability at all.
#
# The pool path and the sudo path are the defaults of
# agent.code-execution.sandbox-slots / -sudo-binary in application.properties, so
# the image is sandboxed without any environment variable; docker-compose.yml
# forwards both for an override. A runtime that cannot switch — no sudo, a pool
# that is missing or unusable — makes execute-code fail closed instead of quietly
# running the program as appuser.
#
# The two ARGs size the pool; the script stays in the image (/usr/local/src), so a
# running container can be provisioned the same way a host is.
# ---------------------------------------------------------------------------
ARG EXECUTE_CODE_FIRST_SLOT=10001
ARG EXECUTE_CODE_SLOT_COUNT=16
COPY docker/install-execute-code-sandbox.sh /usr/local/src/
RUN set -eux; \
    chmod 0755 /usr/local/src/install-execute-code-sandbox.sh; \
    EXECUTE_CODE_FIRST_SLOT="$EXECUTE_CODE_FIRST_SLOT" \
    EXECUTE_CODE_SLOT_COUNT="$EXECUTE_CODE_SLOT_COUNT" \
        /usr/local/src/install-execute-code-sandbox.sh appuser

# ---------------------------------------------------------------------------
# Playwright + Cypress — installed GLOBALLY under /usr/local/lib/node_modules
# so that the per-PR scaffolded `playwright.config.ts` can resolve the bare
# specifier `@playwright/test` (and Cypress respectively) via NODE_PATH
# WITHOUT requiring an `npm install` inside every PR workspace.
#
# `playwright install-deps` (run as root) installs the APT packages Playwright
# needs (fonts, libnss, libasound, …). `playwright install` (run as appuser)
# then drops the browser binaries into PLAYWRIGHT_BROWSERS_PATH inside the
# user's home so the JVM (running as appuser) can find them at run time.
#
# Both tools resolve their downloads from the running architecture, so this
# works unchanged on arm64: Playwright publishes Chromium builds for
# ubuntu-24.04-arm64, and Cypress publishes a linux-arm64 binary. Note that
# on arm64 Cypress can only drive its bundled Electron browser — Cypress does
# not ship Arm builds of Chrome/Firefox — whereas Playwright runs Chromium on
# both architectures.
# ---------------------------------------------------------------------------
RUN npm install -g --omit=optional \
        @playwright/test@1.60.0 \
        playwright@1.60.0 \
        cypress@15 && \
    playwright install-deps chromium && \
    rm -rf /var/lib/apt/lists/* && \
    chown -R appuser:appgroup /home/appuser

USER appuser
RUN playwright install chromium && \
    cypress install

# ---------------------------------------------------------------------------
# Rust (optional, mirrors previous image)
# ---------------------------------------------------------------------------
RUN curl --proto '=https' --tlsv1.2 -sSf https://sh.rustup.rs | sh -s -- -y --profile minimal
ENV PATH="/home/appuser/.cargo/bin:${PATH}"

USER root

# JAVA_HOME for Maven invocations done by the build-validation agents.
ENV JAVA_HOME=/opt/java/openjdk
ENV PATH="${JAVA_HOME}/bin:${PATH}"

# Go path
ENV GOPATH=/home/appuser/go
ENV PATH="${GOPATH}/bin:/usr/lib/go/bin:${PATH}"

WORKDIR /app
COPY --from=build --chown=appuser:appgroup /app/target/*.jar app.jar

# Application SBOM (also embedded in app.jar). See doc/SBOM.md.
COPY --from=app-sbom --chown=appuser:appgroup /application.cdx.json /app/sbom.cdx.json

# Copy prompts directory - these serve as defaults
# They can be overridden by mounting a volume at runtime
COPY --chown=appuser:appgroup prompts/ /app/prompts/

# Verify prompts exist (fail build if missing)
RUN test -f /app/prompts/default.md && echo "Prompts verified"

USER appuser

EXPOSE 8080

HEALTHCHECK --interval=30s --timeout=5s --start-period=30s --retries=3 \
    CMD curl -sf http://localhost:8080/actuator/health || exit 1

ENTRYPOINT ["/usr/bin/tini", "--", "java", \
    "-XX:+UseContainerSupport", \
    "-XX:MaxRAMPercentage=75.0", \
    "-jar", "app.jar" ]


