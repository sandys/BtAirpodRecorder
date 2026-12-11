FROM debian:12-slim
RUN apt-get update \
 && apt-get install -y --no-install-recommends android-tools-adb ca-certificates \
 && rm -rf /var/lib/apt/lists/*
# Keys persist in the mounted /root/.android volume so "Always allow" survives restarts.
ENTRYPOINT ["adb"]
CMD ["-a", "-P", "5037", "server", "nodaemon"]
