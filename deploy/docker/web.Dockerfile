# syntax=docker/dockerfile:1.7
# InventryPro web app: the built React PWA served by nginx, which also forwards /api to the API.
# Build context: the repository root.

FROM node:24-alpine AS build
WORKDIR /src/apps/web
COPY apps/web/package.json apps/web/package-lock.json ./
RUN --mount=type=cache,target=/root/.npm npm ci --no-audit --no-fund
COPY apps/web/ ./
RUN npm run build

FROM nginx:stable-alpine
# Both files are templates: ${...} values are filled in from the environment at start-up (envsubst).
COPY deploy/nginx/security-headers.inc.template /etc/nginx/templates/security-headers.inc.template
COPY deploy/nginx/web.conf.template /etc/nginx/templates/default.conf.template
COPY --chmod=755 deploy/docker/web-runtime-config.sh /docker-entrypoint.d/40-inventrypro-config.sh
COPY --from=build /src/apps/web/dist /usr/share/nginx/html
ENV API_UPSTREAM=http://api:8080 PUBLIC_API_URL=""
EXPOSE 8080
