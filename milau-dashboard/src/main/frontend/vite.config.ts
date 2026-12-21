import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";

// The dashboard can be mounted under any path, so asset URLs are relative and routing uses the hash.
// `npm run dev` proxies the API to a running dashboard: http://localhost:8000, such as
// `./gradlew :milau-dashboard:demo`, or the URL in MILAU_DASHBOARD_URL.
export default defineConfig({
  base: "./",
  plugins: [react()],
  build: {
    assetsDir: "assets",
    sourcemap: false,
  },
  server: {
    proxy: {
      "/api": process.env.MILAU_DASHBOARD_URL ?? "http://localhost:8000",
    },
  },
});
