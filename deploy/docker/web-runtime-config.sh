#!/bin/sh
# Writes the browser's runtime configuration at container start, so one image serves every environment.
# PUBLIC_API_URL empty (the default) means the browser calls /api on the same origin and nginx forwards it.
set -eu
api="${PUBLIC_API_URL:-}"
case "$api" in
  *'"'* | *'\'* | *'<'* | *'>'* | *' '*) echo "PUBLIC_API_URL contains characters that are not allowed in a URL" >&2; exit 1 ;;
esac
printf 'window.__INVENTRYPRO_CONFIG__ = { apiUrl: "%s" };\n' "$api" > /usr/share/nginx/html/config.js
