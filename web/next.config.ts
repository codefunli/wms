import type { NextConfig } from "next";
import createNextIntlPlugin from "next-intl/plugin";

const withNextIntl = createNextIntlPlugin("./src/i18n/request.ts");

const nextConfig: NextConfig = {
  // Self-contained server for the Docker image (web/Dockerfile)
  output: "standalone",
  // Proxy /api to Spring Boot so the browser talks to one origin (no CORS, same cookies)
  async rewrites() {
    const api = process.env.API_URL ?? "http://localhost:8080";
    // /ws carries the STOMP WebSocket (realtime); the dev server forwards the upgrade to the backend
    return [
      { source: "/api/:path*", destination: `${api}/api/:path*` },
      { source: "/ws", destination: `${api}/ws` },
    ];
  },
};

export default withNextIntl(nextConfig);
