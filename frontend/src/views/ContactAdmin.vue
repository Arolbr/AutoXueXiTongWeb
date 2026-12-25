<script setup lang="ts">
import { onMounted, ref } from "vue";
import { api } from "../api";

const info = ref<any>({ enabled: false });
const busy = ref(false);
const msg = ref("");
const err = ref("");
const fileInput = ref<HTMLInputElement | null>(null);
const picked = ref<File | null>(null);
const preview = ref("");

async function load() {
  err.value = "";
  try { info.value = await api.adminContactQr(); }
  catch (e: any) { err.value = e?.message || "读取联系方式二维码失败"; }
}

function onPick(e: Event) {
  err.value = "";
  msg.value = "";
  const input = e.target as HTMLInputElement;
  const f = input.files && input.files[0] ? input.files[0] : null;
  picked.value = f;
  if (preview.value) URL.revokeObjectURL(preview.value);
  preview.value = f ? URL.createObjectURL(f) : "";
  if (f && !["image/png", "image/jpeg", "image/gif", "image/webp"].includes(f.type)) {
    err.value = "仅支持 PNG / JPG / GIF / WEBP 图片";
    picked.value = null;
  }
  if (f && f.size > 3 * 1024 * 1024) {
    err.value = "二维码图片不能超过 3MB";
    picked.value = null;
  }
}

async function upload() {
  if (!picked.value) { err.value = "请先选择二维码图片"; return; }
  busy.value = true; err.value = ""; msg.value = "";
  try {
    const r = await api.adminContactQrUpload(picked.value);
    info.value = r;
    picked.value = null;
    if (preview.value) { URL.revokeObjectURL(preview.value); preview.value = ""; }
    if (fileInput.value) fileInput.value.value = "";
    msg.value = "联系方式二维码已保存，用户登录后会弹出显示";
  } catch (e: any) {
    err.value = e?.message || "上传失败";
  } finally { busy.value = false; }
}

async function remove() {
  if (!confirm("确定删除联系方式二维码？删除后用户端不再弹出二维码，右下角按钮提示管理员未设置。")) return;
  busy.value = true; err.value = ""; msg.value = "";
  try {
    await api.adminContactQrDelete();
    info.value = { enabled: false };
    msg.value = "联系方式二维码已删除";
  } catch (e: any) {
    err.value = e?.message || "删除失败";
  } finally { busy.value = false; }
}

onMounted(load);
</script>

<template>
  <section class="contact-admin">
    <h2>系统设置</h2>
    <div class="card">
      <h3>群二维码或联系方式二维码图片添加</h3>
      <p class="hint">
        上传后的图片会保存在服务器数据库；用户登录后自动弹窗展示，文案为「如果刷课中出现问题或无法解决的困难请扫码反馈」。用户端右下角「联系管理员」按钮可再次打开。
      </p>
      <p class="hint">支持 PNG / JPG / GIF / WEBP，单张不超过 3MB；不接受 SVG 等可执行脚本格式。</p>

      <div v-if="info.enabled && info.image" class="current">
        <div class="label">当前已上传的二维码</div>
        <img :src="info.image" alt="群二维码或联系方式二维码" class="qr-preview" />
        <p class="hint">更新时间：{{ info.updatedAt || "-" }} · {{ info.size || 0 }} 字节 · {{ info.mime || "" }}</p>
        <div class="bar">
          <button class="danger" :disabled="busy" @click="remove">删除当前二维码</button>
        </div>
      </div>
      <p v-else class="empty">尚未上传群二维码 / 联系方式二维码。</p>

      <hr />
      <div class="upload-row">
        <label class="pick-label">群二维码或联系方式二维码图片添加</label>
        <input ref="fileInput" type="file" accept="image/png,image/jpeg,image/gif,image/webp" @change="onPick" />
      </div>
      <div v-if="preview" class="preview-wrap">
        <div class="label">待上传预览（点击「上传并保存」后生效）</div>
        <img :src="preview" alt="待上传二维码预览" class="qr-preview" />
      </div>
      <p v-if="msg" class="msg">{{ msg }}</p>
      <p v-if="err" class="err">{{ err }}</p>
      <div class="bar">
        <button class="primary" :disabled="busy || !picked" @click="upload">{{ busy ? "上传中…" : "上传并保存" }}</button>
      </div>
    </div>
  </section>
</template>

<style scoped>
.contact-admin { max-width: 760px; }
.card { background: #141a24; border: 1px solid #222a37; border-radius: 14px; padding: 18px; margin-bottom: 14px; }
.card h3 { margin: 0 0 10px; font-size: 15px; color: #e2ecff; }
.hint { color: #8fa3c0; font-size: 12.5px; line-height: 1.7; margin: 6px 0; }
.current, .preview-wrap { margin: 14px 0; padding: 12px; border: 1px dashed #2a3a50; border-radius: 10px; background: #101722; }
.label { font-size: 12.5px; color: #b7c6dd; margin-bottom: 8px; }
.qr-preview { display: block; max-width: 260px; max-height: 360px; width: auto; height: auto; border-radius: 10px; background: #fff; padding: 6px; margin: 8px 0; }
.empty { color: #ffd166; font-size: 13px; margin: 12px 0; }
hr { border: none; border-top: 1px solid #223044; margin: 16px 0; }
.upload-row { display: flex; flex-direction: column; gap: 8px; margin: 10px 0; }
.pick-label { color: #cfe0ff; font-size: 13px; font-weight: 600; }
.bar { display: flex; gap: 10px; align-items: center; margin-top: 12px; flex-wrap: wrap; }
.msg { color: #7fd18b; font-size: 12.5px; }
.err { color: #ff9a9a; font-size: 12.5px; }
.danger { border-color: #7a2c2c; color: #ff9a9a; background: rgba(122,44,44,.16); }
</style>
