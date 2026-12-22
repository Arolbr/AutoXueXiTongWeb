<script setup lang="ts">
import pkg from "../../package.json";

/**
 * 统一的站点页脚（只放源码/许可证入口与法律声明；品牌标语放在顶部菜单栏）。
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
      <div class="foot-top">
        <nav class="foot-links" aria-label="项目源码与许可证">
          <a :href="sourceUrl" target="_blank" rel="noopener noreferrer">项目源码</a>
          <span class="foot-sep" aria-hidden="true">·</span>
          <a :href="licenseUrl" target="_blank" rel="noopener noreferrer">AGPL-3.0</a>
        </nav>
        <div class="foot-meta">v{{ version }} · AGPL-3.0</div>
      </div>

      <div class="foot-legal" id="legal-notice">
        <div class="foot-legal-head">
          <span class="foot-legal-title">版权与免责声明</span>
          <span class="foot-sep" aria-hidden="true">·</span>
          <span>Copyright © 2026 Arolbr</span>
        </div>
        <p>本软件按现状提供，不提供任何明示或默示担保。</p>
        <p>你可以在遵守 AGPL-3.0 许可证条款的前提下复制、修改和再分发本程序。</p>
      </div>
      <div class="foot-sponsor">Hosting sponsored by Simafri (managed VPS)</div>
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
  line-height: 1.65;
  -webkit-backdrop-filter: blur(8px);
  backdrop-filter: blur(8px);
}
.foot-inner {
  max-width: 960px;
  margin: 0 auto;
  padding: 14px 24px 18px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.foot-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}
.foot-links { display: flex; align-items: center; gap: 6px; }
.foot-links a {
  color: #b9c8e6;
  text-decoration: none;
  padding: 2px 4px;
  border-radius: 4px;
  transition: color .15s, background .15s;
}
.foot-links a:hover { color: #fff; background: rgba(122, 162, 255, .12); }
.foot-sep { color: var(--muted); opacity: .5; }
.foot-meta {
  flex: 0 0 auto;
  color: var(--muted);
  opacity: .8;
  font-size: 11.5px;
  letter-spacing: .3px;
}
.foot-legal {
  border-top: 1px solid rgba(255, 255, 255, .06);
  padding-top: 9px;
  display: flex;
  flex-direction: column;
  gap: 1px;
  color: var(--muted);
  font-size: 11.5px;
  line-height: 1.75;
  text-align: center;
}
.foot-legal-head {
  display: flex;
  justify-content: center;
  align-items: center;
  flex-wrap: wrap;
  gap: 5px;
  color: #aab9d6;
  font-weight: 500;
}
.foot-legal-title { color: #b9c8e6; }
.foot-legal p { margin: 0; }
.foot-sponsor {
  text-align: center;
  font-size: 11px;
  letter-spacing: .2px;
  color: var(--muted);
  opacity: .82;
}

@media (max-width: 720px) {
  .site-footer { padding-bottom: calc(74px + env(safe-area-inset-bottom)); }
  .foot-inner { padding: 14px 14px 16px; gap: 8px; }
  .foot-top { flex-direction: column; justify-content: center; gap: 4px; }
  .foot-legal { font-size: 11px; line-height: 1.7; }
}
</style>
