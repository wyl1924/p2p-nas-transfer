import { defineConfig } from "vite";
import vue from "@vitejs/plugin-vue";
import path from "node:path";
import { fileURLToPath } from "node:url";

const rootDir = fileURLToPath(new URL(".", import.meta.url));
const signalProxyTarget = process.env.VITE_SIGNAL_PROXY_TARGET || "http://127.0.0.1:8080";

export default defineConfig({
  // The same build runs over HTTP and in Electron via file://.
  base: "./",
  plugins: [vue()],
  server: {
    proxy: {
      "/ws": {
        target: signalProxyTarget,
        ws: true,
        changeOrigin: true
      },
      "/health": {
        target: signalProxyTarget,
        changeOrigin: true
      },
      "/version": {
        target: signalProxyTarget,
        changeOrigin: true
      },
      "/ice-config": {
        target: signalProxyTarget,
        changeOrigin: true
      }
    }
  },
  resolve: {
    alias: {
      "@": path.resolve(rootDir, "src/renderer")
    }
  },
  build: {
    outDir: "dist",
    emptyOutDir: true,
    rollupOptions: {
      output: {
        manualChunks(id) {
          if (!id.includes("node_modules")) {
            return undefined;
          }

          if (id.includes("node_modules/@noble/")) {
            return "vendor-http-crypto";
          }

          if (id.includes("node_modules/element-plus")) {
            return "vendor-element-plus";
          }

          if (id.includes("node_modules/vue") || id.includes("node_modules/@vue")) {
            return "vendor-vue";
          }

          return "vendor-misc";
        }
      }
    }
  }
});
