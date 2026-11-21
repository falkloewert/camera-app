FROM eclipse-temurin:17-jdk-jammy

ARG CMDLINE_TOOLS_VERSION=13114758

ENV ANDROID_HOME=/opt/android-sdk \
    ANDROID_SDK_ROOT=/opt/android-sdk \
    ANDROID_USER_HOME=/gradle-cache/.android \
    GRADLE_USER_HOME=/gradle-cache \
    HOME=/gradle-cache \
    DEBIAN_FRONTEND=noninteractive

ENV PATH="${ANDROID_HOME}/cmdline-tools/latest/bin:${ANDROID_HOME}/platform-tools:${PATH}"

RUN apt-get update && apt-get install -y --no-install-recommends \
        ca-certificates \
        curl \
        git \
        unzip \
    && rm -rf /var/lib/apt/lists/*

RUN mkdir -p "${ANDROID_HOME}/cmdline-tools" /gradle-cache /workspace \
    && curl -fsSL "https://dl.google.com/android/repository/commandlinetools-linux-${CMDLINE_TOOLS_VERSION}_latest.zip" -o /tmp/cmdline-tools.zip \
    && unzip -q /tmp/cmdline-tools.zip -d "${ANDROID_HOME}/cmdline-tools" \
    && mv "${ANDROID_HOME}/cmdline-tools/cmdline-tools" "${ANDROID_HOME}/cmdline-tools/latest" \
    && rm -f /tmp/cmdline-tools.zip

RUN ANDROID_USER_HOME=/tmp/.android yes | sdkmanager --licenses > /dev/null \
    && ANDROID_USER_HOME=/tmp/.android sdkmanager \
        "platform-tools" \
        "platforms;android-36" \
        "build-tools;36.0.0" \
        "build-tools;35.0.0" \
    && rm -rf /tmp/.android \
    && mkdir -p /gradle-cache/.android \
    && chmod -R a+rX "${ANDROID_HOME}" \
    && chmod -R 0777 /gradle-cache

WORKDIR /workspace
