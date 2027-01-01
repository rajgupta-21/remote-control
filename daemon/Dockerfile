# rc daemon, Cloudflare tunnel and admin portal in one image.
# The admin portal is part of the daemon process (daemon/src/admin), so one container runs all three:
#   rc supervise -> rc start (daemon + admin portal) and rc tunnel (cloudflared)
FROM node:22-bookworm-slim

ARG TARGETARCH
# Claude Code CLI for sessions and titles. Use --build-arg INSTALL_CLAUDE_CLI=false to leave it out.
ARG INSTALL_CLAUDE_CLI=true

# git: the daemon runs git in every project. ca-certificates + curl: fetch cloudflared and talk to Cloudflare.
RUN apt-get update \
 && apt-get install -y --no-install-recommends git ca-certificates curl openssh-client procps \
 && rm -rf /var/lib/apt/lists/*

# cloudflared: the quick tunnel that carries the phone's connection.
RUN curl -fsSL -o /usr/local/bin/cloudflared "https://github.com/cloudflare/cloudflared/releases/latest/download/cloudflared-linux-${TARGETARCH}" \
 && chmod +x /usr/local/bin/cloudflared

RUN if [ "$INSTALL_CLAUDE_CLI" = "true" ]; then npm install -g @anthropic-ai/claude-code; fi

WORKDIR /app
COPY package.json package-lock.json ./
RUN npm ci --omit=dev
COPY bin ./bin
COPY src ./src
COPY web ./web
COPY docker-entrypoint.sh /usr/local/bin/docker-entrypoint.sh
RUN chmod +x /usr/local/bin/docker-entrypoint.sh \
 && mkdir -p /home/node/.remote-control \
 && chown -R node:node /home/node/.remote-control

# rc keeps its config, token, logs and sessions here; the compose file mounts a volume on it.
ENV RC_HOME=/home/node/.remote-control
USER node
ENTRYPOINT ["docker-entrypoint.sh"]
