<script setup lang="ts">
import pkg from "../../package.json";

/**
 * 统一的站点页脚：登录页与登录后的页面都会显示。
 *
 * 「项目源码」默认指向当前版本对应的 GitHub Release Tag（v{version}），
 * 固定版本而不是易变的 main 分支；发布新版本时同步打 tag 即可。
 * 也可以构建时用环境变量覆盖：
 *   VITE_SOURCE_URL=https://github.com/<owner>/<repo>/releases/tag/v0.1.0
 *   VITE_LICENSE_URL=https://github.com/<owner>/<repo>/blob/v0.1.0/LICENSE
 */
const REPO_URL = "https://github.com/Arolbr/AutoXueXiTongWeb";
const version = String((pkg as any).version || "0.1.0");
const versionTag = `v${version}`;
const env = ((import.meta as any).env || {}) as Record<string, string | undefined>;
const sourceUrl = env.VITE_SOURCE_URL || `${REPO_URL}/releases/tag/${versionTag}`;
const licenseUrl = env.VITE_LICENSE_URL || `${REPO_URL}/blob/${versionTag}/LICENSE`;
</script>

<template>
  <footer class="site-footer" aria-label="法律与版权声明">
    <div class="foot-inner">
      <div class="foot-brand">
        <div class="foot-title">SuperStar</div>
        <div class="foot-tag">开源 · 透明 · 持续维护</div>
      </div>

      <nav class="foot-links" aria-label="项目源码与许可证">
        <a :href="sourceUrl" target="_blank" rel="noopener noreferrer">项目源码</a>
        <span class="foot-sep" aria-hidden="true">·</span>
        <a :href="licenseUrl" target="_blank" rel="noopener noreferrer">AGPL-3.0</a>
      </nav>

      <div class="foot-legal" id="legal-notice">
        <div class="foot-legal-title">版权与免责声明</div>
        <div>Copyright © 2026 Arolbr</div>
        <p>本软件按现状提供，不提供任何明示或默示担保。</p>
        <p>你可以在遵守 AGPL-3.0 许可证条款的前提下复制、修改和再分发本程序。</p>
      </div>

      <div class="foot-meta">v{{ version }} · AGPL-3.0</div>
    </div>
  </footer>
</template>

<style scoped>
.site-footer {
  margin-top: auto;
  border-top: 1px solid var(--line);
  background: rgba(11, 14, 20, .72);
  color: var(--muted);
  font-size: 12px;
  line-height: 1.6;
  -webkit-backdrop-filter: blur(8px);
  backdrop-filter: blur(8px);
}
.foot-inner {
  max-width: 1200px;
  margin: 0 auto;
  padding: 18px 24px;
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px 22px;
}
.foot-brand { display: flex; flex-direction: column; gap: 2px; }
.foot-title {
  font-size: 14px;
  font-weight: 700;
  letter-spacing: .8px;
  background: linear-gradient(120deg, #7aa2ff, #b98cff);
  -webkit-background-clip: text;
  background-clip: text;
  color: transparent;
}
.foot-tag { color: var(--muted); font-size: 11.5px; letter-spacing: .4px; }
.foot-links { display: flex; align-items: center; gap: 8px; }
.foot-links a {
  color: #b9c8e6;
  text-decoration: none;
  border-bottom: 1px dashed rgba(185, 200, 230, .35);
  transition: color .15s, border-color .15s;
}
.foot-links a:hover { color: #fff; border-bottom-color: rgba(255, 255, 255, .75); }
.foot-sep { color: var(--muted); opacity: .6; }
.foot-legal {
  margin-left: auto;
  text-align: right;
  display: flex;
  flex-direction: column;
  gap: 1px;
}
.foot-legal-title { color: #b9c8e6; font-weight: 600; font-size: 12px; }
.foot-legal p { margin: 0; }
.foot-meta { flex: 0 0 auto; color: var(--muted); opacity: .75; font-size: 11.5px; }

@media (max-width: 720px) {
  .site-footer { padding-bottom: calc(74px + env(safe-area-inset-bottom)); }
  .foot-inner { padding: 16px 14px; flex-direction: column; align-items: flex-start; gap: 8px; }
  .foot-legal { margin-left: 0; text-align: left; }
  .foot-meta { display: none; }
}
</style>
