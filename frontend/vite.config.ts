import { defineConfig } from "vite";
import vue from "@vitejs/plugin-vue";

export default defineConfig({
  plugins: [vue()],
  server: {
    host: true,          // 监听 0.0.0.0，ngrok / 局域网都能访问
    port: 5173,
    strictPort: true,
    // 用 ngrok 之类的隧道访问时，Vite 会做 Host 校验；这里放行隧道域名。
    // true = 不校验（内网/隧道场景最省事）；也可以只列具体域名。
    allowedHosts: true,
    proxy: {
      "/api": "http://127.0.0.1:8080",
      "/ws": { target: "ws://127.0.0.1:8080", ws: true }
    }
  }
});
