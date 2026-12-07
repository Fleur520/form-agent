<script setup lang="ts">
import { ref } from 'vue'
const config = ref(JSON.stringify([
  { code:'wbc', label:'白细胞计数', type:'decimal', aliases:['WBC'], unit:'10^9/L', required:true },
  { code:'hgb', label:'血红蛋白', type:'decimal', aliases:['HGB'], unit:'g/L', required:true }
], null, 2))
const documentText = ref('WBC: 6.25 10^9/L\nHGB: 112 g/L')
const image = ref('')
const result = ref('')
const error = ref('')
const busy = ref(false)
function selectFile(event: Event) {
  image.value = ''
  const file = (event.target as HTMLInputElement).files?.[0]
  if (!file) return
  if (!['image/png','image/jpeg'].includes(file.type) || file.size > 10_000_000) {
    error.value = '请选择 10MB 以内的 PNG/JPEG 图片'; return
  }
  const reader = new FileReader()
  reader.onload = () => { image.value = String(reader.result); error.value = '' }
  reader.onerror = () => { error.value = '图片读取失败' }
  reader.readAsDataURL(file)
}
async function extract() {
  busy.value = true; error.value = ''; result.value = ''
  try {
    const fields = JSON.parse(config.value)
    const response = await fetch('/api/extract', {
      method:'POST', headers:{'Content-Type':'application/json'},
      body:JSON.stringify({fields, document_text:image.value ? '' : documentText.value, image_data_uri:image.value || null})
    })
    const data = await response.json()
    if (!response.ok) throw new Error(typeof data.detail === 'string' ? data.detail : '请求参数或服务异常')
    result.value = JSON.stringify(data, null, 2)
  } catch (e) { error.value = e instanceof Error ? e.message : '请求失败' }
  finally { busy.value = false }
}
</script>
<template>
  <main>
    <header><span class="brand">FormAgent</span><span class="tag">开发演示 · v0.1</span></header>
    <h1>智能文档结构化</h1>
    <p class="muted">动态表单 Schema → 文档证据 → GLM 提取 → 待审核草稿。仅使用模拟或脱敏文档。</p>
    <section class="workspace">
      <el-card shadow="never">
        <template #header>01 / 表单字段配置</template>
        <el-input v-model="config" type="textarea" :rows="16" />
      </el-card>
      <el-card shadow="never">
        <template #header>02 / 文档证据</template>
        <el-input v-model="documentText" type="textarea" :rows="10" />
        <p class="muted">可选图片（真实 OCR 需要 live 模式，会产生 API 费用）</p>
        <input type="file" accept="image/png,image/jpeg" @change="selectFile">
        <el-button v-if="image" text @click="image=''">改用文本</el-button>
        <div class="actions"><el-button type="primary" :loading="busy" @click="extract">执行提取</el-button></div>
      </el-card>
    </section>
    <el-alert v-if="error" :title="error" type="error" :closable="false" />
    <el-card shadow="never" class="output">
      <template #header>03 / 提取结果（待审核，不自动入库）</template>
      <pre>{{ result || '尚未执行提取' }}</pre>
    </el-card>
  </main>
</template>
<style>
*{box-sizing:border-box}body{margin:0;background:#f4f6f8;color:#182b39;font-family:system-ui,sans-serif}main{max-width:1120px;margin:auto;padding:28px}header{display:flex;align-items:center;justify-content:space-between;border-bottom:1px solid #dce3e9;padding-bottom:20px}.brand{font-size:23px;font-weight:750;color:#136b65}.tag,.muted{color:#64748b;font-size:14px}h1{font-size:32px;margin:30px 0 8px}.workspace{display:grid;grid-template-columns:1fr 1fr;gap:18px;margin:24px 0}.actions{margin-top:22px}.output{margin-top:18px}pre{white-space:pre-wrap;overflow-wrap:anywhere;font-size:13px;line-height:1.6}@media(max-width:760px){.workspace{grid-template-columns:1fr}main{padding:16px}}
</style>
