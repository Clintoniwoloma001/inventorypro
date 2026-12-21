// Runtime configuration. In Docker this file is rewritten at container start from environment variables,
// so one build serves every environment. An empty apiUrl means "same origin" (the web server proxies /api).
window.__INVENTRYPRO_CONFIG__ = { apiUrl: "" };
