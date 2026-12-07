<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import MedicalWorkspace from './MedicalWorkspace.vue'
import MedicalAdmin from './MedicalAdmin.vue'
type Field = {code:string; label:string; type:string; aliases:string[]; description:string; unit:string|null; required:boolean; options:string[];excludeKeywords?:string[];section?:string;selectionStrategy?:string;group?:string;children?:Field[];medicalConcept?:string;medicalValue?:string}
type FormSchema = {formKey:string; name:string; fields:Field[];domain?:string;extractionRules?:string}
type FormVersion = {id:string; version:number; schema:FormSchema; createdAt:string}
type Evidence = {id:string; page:number|null; text:string; bbox:number[]|null}
type Draft = {status:string;rawValue:string|null;rawUnit:string|null;evidenceBlockIds:string[];issues:string[];reviewStatus:string;rows?:Record<string,Draft>[]}
type Task = {id:string;formVersionId:string;status:string;attempts?:number;input:{documentText:string;imageDataUri:string;filename:string};result:{mode?:string;draft?:Record<string,Draft>;evidence?:Evidence[];error?:string;metrics?:{durationMs:number;ocrCacheHit:boolean;artifactHash:string;promptVersion:string}}|null;review:{values:Record<string,unknown>;audit:Record<string,unknown>;reviewedAt:string}|null}
type Summary = {id:string;formName:string;formKey:string;version:number;status:string;createdAt:string}
const sampleFields = ():Field[]=>[
  {code:'wbc',label:'白细胞计数',type:'decimal',aliases:['WBC','白细胞'],description:'本次实测结果，不取参考范围',unit:'10^9/L',required:true,options:[]},
  {code:'hgb',label:'血红蛋白',type:'decimal',aliases:['HGB','Hb'],description:'本次实测结果',unit:'g/L',required:true,options:[]},
  {code:'date',label:'检验日期',type:'date',aliases:['Date','日期'],description:'本次检验日期',unit:null,required:false,options:[]}
]
const schema = ref<FormSchema>({formKey:'blood_count',name:'血常规采集表',fields:sampleFields()})
const forms = ref<FormVersion[]>([])
type SavedDraft={id:string;revision:number;schema:FormSchema;updatedAt:string}
const savedDrafts=ref<SavedDraft[]>([])
const draftId=ref('')
const draftRevision=ref(0)
async function listDrafts(){savedDrafts.value=await api<SavedDraft[]>('/drafts')}
async function loadDraft(){await run(async()=>{if(!draftId.value)return;const d=await api<SavedDraft>('/drafts/'+draftId.value);schema.value=d.schema;draftRevision.value=d.revision;proposal.value=null;promptPreview.value=''})}
async function saveDraft(){await run(async()=>{const d=await api<SavedDraft>(draftId.value&&draftRevision.value?'/drafts/'+draftId.value:'/drafts',draftId.value&&draftRevision.value?'PUT':'POST',{schema:schema.value,revision:draftRevision.value});draftId.value=d.id;draftRevision.value=d.revision;await listDrafts();notice.value='草稿已保存，修订 '+d.revision})}
const selectedId = ref('')
const chosenForm = computed(()=>forms.value.find(f=>f.id===selectedId.value))
const activeForm = ref<FormVersion|null>(null)
const tasks = ref<Summary[]>([])
const task = ref<Task|null>(null)
const step = ref<'form'|'extract'|'review'|'records'|'medical'|'medicalAdmin'>('form')
const documentText = ref('WBC: 6.25 10^9/L\nHGB: 112 g/L\nDate: 2026-12-07')
const fileData = ref('')
const filename = ref('')
const loadingFile = ref(false)
const busy = ref(false)
const error = ref('')
const notice = ref('')
const selectedEvidence = ref<string[]>([])
const visionSuggestions = ref<Record<string,{status:string;rawValue:string|null;rawUnit:string|null;quote:string}>>({})
async function inspectVision(code:string){await run(async()=>{
  if(!task.value||!window.confirm('将调用付费 GLM 视觉模型核对当前字段，是否继续？'))return
  const r=await api<{result:{suggestion:{status:string;rawValue:string|null;rawUnit:string|null;quote:string}}}>('/tasks/'+task.value.id+'/vision/'+code,'POST',{confirmed:true})
  visionSuggestions.value[code]=r.result.suggestion
})}
const values = ref<Record<string,string>>({})
const tableRows=ref<Record<string,Record<string,string|null>[]>>({})
function addReviewRow(field:Field){(tableRows.value[field.code]??=[]).push(Object.fromEntries((field.children||[]).map(c=>[c.code,null])))}
function removeReviewRow(code:string,index:number){tableRows.value[code]?.splice(index,1)}
function tableCellEvidence(code:string,index:number,column:string){selectedEvidence.value=task.value?.result?.draft?.[code]?.rows?.[index]?.[column]?.evidenceBlockIds||[]}
const notes = ref<Record<string,string>>({})
const confirmed = ref(false)
const requestId = ref('')
const requestSignature = ref('')
const filter = ref('')
const copilotSession = ref('')
const copilotInput = ref('')
const copilotHistory = ref<{role:string;content:string}[]>([])
const proposal = ref<{proposalId:string;schema:FormSchema}|null>(null)
const promptPreview = ref('')
let pollTimer:ReturnType<typeof setInterval>|undefined
let eventSource:EventSource|undefined
function subscribeTask(id:string){
  eventSource?.close();const source=new EventSource('/api/tasks/'+id+'/events');eventSource=source
  source.addEventListener('status',event=>{const status=JSON.parse((event as MessageEvent).data).status;if(!['PENDING','RUNNING'].includes(status)){source.close();if(task.value?.id===id&&!busy.value)void run(async()=>{await openTask(id);await loadTasks()})}})
  source.onerror=()=>{source.close();if(eventSource===source)eventSource=undefined}
}
async function retryTask(){await run(async()=>{if(!task.value||!window.confirm('重新执行可能产生新的模型费用，确认重试？'))return;const id=task.value.id;await api('/tasks/'+id+'/retry','POST',{confirmed:true});await openTask(id)})}
async function cancelTask(){await run(async()=>{if(!task.value)return;const id=task.value.id;await api('/tasks/'+id+'/cancel','POST');await openTask(id)})}
async function sendCopilot(){await run(async()=>{
  if(!copilotInput.value.trim())throw new Error('请输入表单配置要求')
  if(!copilotSession.value){const s=await api<{id:string}>('/copilot/sessions','POST');copilotSession.value=s.id}
  const message=copilotInput.value
  const r=await api<{reply:string;proposalId?:string;schema?:FormSchema}>('/copilot/sessions/'+copilotSession.value+'/chat','POST',{schema:schema.value,message})
  copilotHistory.value.push({role:'user',content:message},{role:'assistant',content:r.reply})
  proposal.value=r.proposalId&&r.schema?{proposalId:r.proposalId,schema:r.schema}:null
  copilotInput.value=''
})}
async function applyProposal(){await run(async()=>{
  const p=proposal.value;if(!p)return
  const r=await api<{schema:FormSchema}>('/copilot/proposals/'+p.proposalId+'/apply','POST',{confirmed:true,schema:schema.value})
  schema.value=r.schema;proposal.value=null;promptPreview.value='';notice.value='建议已应用到本地草稿，需重新发布才能生效'
})}
async function rejectProposal(){await run(async()=>{
  if(!proposal.value)return
  await api('/copilot/proposals/'+proposal.value.proposalId+'/reject','POST')
  proposal.value=null
})}
async function previewPrompt(){await run(async()=>{
  promptPreview.value=JSON.stringify(await api('/copilot/preview','POST',{schema:schema.value}),null,2)
})}
const diff = computed(()=>{
  if(!proposal.value)return []
  const before=schema.value, after=proposal.value.schema
  const changes:{path:string;before:string;after:string}[]=[]
  for(const key of ['name','domain','extractionRules'] as const){
    if((before[key]||'')!==(after[key]||''))changes.push({path:key,before:before[key]||'',after:after[key]||''})
  }
  const old=new Map(before.fields.map(f=>[f.code,f]))
  const next=new Map(after.fields.map(f=>[f.code,f]))
  for(const code of new Set([...old.keys(),...next.keys()])){
    const a=old.get(code),b=next.get(code)
    if(!a||!b){changes.push({path:code,before:a?JSON.stringify(a):'（新增）',after:b?JSON.stringify(b):'（删除）'});continue}
    for(const key of ['label','type','aliases','description','unit','required','options','excludeKeywords','section','selectionStrategy','group','children','medicalConcept','medicalValue'] as const){
      const x=a[key]??'',y=b[key]??''
      if(JSON.stringify(x)!==JSON.stringify(y))changes.push({path:code+'.'+key,before:JSON.stringify(x),after:JSON.stringify(y)})
    }
  }
  if(before.fields.map(f=>f.code).join(',')!==after.fields.map(f=>f.code).join(','))changes.push({path:'字段顺序',before:before.fields.map(f=>f.code).join(','),after:after.fields.map(f=>f.code).join(',')})
  return changes
})
const sourceMode = ref<'text'|'file'>('text')
const visibleFields = computed(()=>activeForm.value?.schema.fields||[])
const statuses:Record<string,string>={PENDING:'排队中',RUNNING:'提取中',REVIEW:'待审核',FAILED:'失败',COMPLETED:'已入库'}
const titles = [{id:'form',label:'01 表单设计'},{id:'extract',label:'02 文档采集'},{id:'review',label:'03 原文审核'},{id:'records',label:'04 数据中心'},{id:'medical',label:'05 医疗采集'},{id:'medicalAdmin',label:'06 医疗治理'}] as const
async function api<T>(path:string, method='GET', body?:unknown):Promise<T>{
  const response=await fetch('/api'+path,{method,headers:body?{'Content-Type':'application/json'}:undefined,body:body?JSON.stringify(body):undefined})
  const data=await response.json()
  if(!response.ok) throw new Error(typeof data.detail==='string'?data.detail:'服务请求失败')
  return data as T
}
async function run(fn:()=>Promise<void>){
  if(busy.value)return
  busy.value=true;error.value='';notice.value=''
  try{await fn()}catch(e){error.value=e instanceof Error?e.message:'操作失败'}finally{busy.value=false}
}
async function loadForms(){forms.value=await api<FormVersion[]>('/forms');if(!selectedId.value&&forms.value.length)selectedId.value=forms.value[0].id}
async function loadTasks(){tasks.value=await api<Summary[]>('/tasks'+(filter.value?'?status='+filter.value:''))}
onMounted(()=>{
  void run(async()=>{await loadForms();await loadTasks()})
  pollTimer=setInterval(()=>{
    if(busy.value||step.value!=='review'||!task.value||!['PENDING','RUNNING'].includes(task.value.status))return
    const id=task.value.id
    void run(async()=>{const state=await api<{status:string}>('/tasks/'+id+'/status');if(!['PENDING','RUNNING'].includes(state.status)){await openTask(id);await loadTasks()}else if(task.value?.id===id){task.value.status=state.status}})
  },2500)
})
onUnmounted(()=>{if(pollTimer)clearInterval(pollTimer);eventSource?.close()})
function addColumn(f:Field){if(!f.children)f.children=[];let i=f.children.length+1;while(f.children.some(c=>c.code==='col_'+i))i++;f.children.push({code:'col_'+i,label:'新列',type:'string',aliases:[],description:'',unit:null,required:false,options:[]})}
function addField(){let i=schema.value.fields.length+1;while(schema.value.fields.some(f=>f.code==='field_'+i))i++;schema.value.fields.push({code:'field_'+i,label:'新字段',type:'string',aliases:[],description:'',unit:null,required:false,options:[]})}
function moveField(i:number,d:number){const j=i+d;if(j<0||j>=schema.value.fields.length)return;const a=schema.value.fields;[a[i],a[j]]=[a[j],a[i]]}
function editSelected(){if(chosenForm.value)schema.value=JSON.parse(JSON.stringify(chosenForm.value.schema))}
async function publish(){await run(async()=>{
  const f=await api<FormVersion>('/forms/publish','POST',schema.value)
  await loadForms();selectedId.value=f.id;notice.value='已发布 V'+f.version;step.value='extract'
})}
function selectFile(event:Event){
  const input=event.target as HTMLInputElement
  fileData.value='';filename.value='';error.value=''
  const file=input.files?.[0];if(!file)return
  if(!['image/png','image/jpeg','application/pdf'].includes(file.type)||file.size>10_000_000){error.value='请选择 10MB 内 PNG/JPEG/PDF';return}
  loadingFile.value=true
  const reader=new FileReader()
  reader.onload=()=>{fileData.value=String(reader.result);filename.value=file.name;loadingFile.value=false}
  reader.onerror=()=>{error.value='读取文件失败';loadingFile.value=false}
  reader.readAsDataURL(file)
}
async function openTask(id:string){
  const t=await api<Task>('/tasks/'+id)
  const f=await api<FormVersion>('/forms/'+t.formVersionId)
  task.value=t;activeForm.value=f;selectedEvidence.value=[];confirmed.value=false;visionSuggestions.value={}
  if(t.status==='REVIEW'||t.status==='COMPLETED'){
    const history=await api<{fieldCode:string;result:{suggestion:{status:string;rawValue:string|null;rawUnit:string|null;quote:string}}}[]>('/tasks/'+id+'/vision')
    for(const h of history)if(!visionSuggestions.value[h.fieldCode])visionSuggestions.value[h.fieldCode]=h.result.suggestion
  }
  values.value={};notes.value={};tableRows.value={}
  for(const field of f.schema.fields){
    const stored=t.review?.values[field.code]
    if(field.type==='table'){
      const rows=t.status==='COMPLETED'?stored:(t.result?.draft?.[field.code]?.rows||[]).map(row=>Object.fromEntries(Object.entries(row).map(([k,v])=>[k,v.rawValue])))
      tableRows.value[field.code]=Array.isArray(rows)?rows.map(row=>Object.fromEntries(Object.entries(row).map(([k,v])=>[k,v==null?null:String(v)]))):[];notes.value[field.code]='';continue
    }
    values.value[field.code]=t.status==='COMPLETED'?(stored==null?'':String(stored)):(t.result?.draft?.[field.code]?.rawValue||'')
    notes.value[field.code]=''
  }
  step.value='review'
  if(['PENDING','RUNNING'].includes(t.status)&&!eventSource)subscribeTask(id)
  else if(!['PENDING','RUNNING'].includes(t.status)){eventSource?.close();eventSource=undefined}
}
async function extract(){await run(async()=>{
  if(!selectedId.value)throw new Error('请先发布并选择表单')
  if(sourceMode.value==='file'&&!fileData.value)throw new Error('请选择文件')
  if(sourceMode.value==='text'&&!documentText.value.trim())throw new Error('请输入模拟或脱敏的 OCR 文本')
  const payload={formVersionId:selectedId.value,documentText:sourceMode.value==='text'?documentText.value:'',imageDataUri:sourceMode.value==='file'?fileData.value:'',filename:sourceMode.value==='file'?filename.value:''}
  const signature=JSON.stringify(payload)
  if(!requestId.value||requestSignature.value!==signature){requestId.value=crypto.randomUUID();requestSignature.value=signature}
  const t=await api<Task>('/tasks','POST',{...payload,taskId:requestId.value})
  await openTask(t.id);await loadTasks()
  requestId.value='';requestSignature.value=''
})}
function evidenceFor(code:string){const d=task.value?.result?.draft?.[code];selectedEvidence.value=d?.rows?[...new Set(d.rows.flatMap(r=>Object.values(r).flatMap(c=>c.evidenceBlockIds||[])))]:d?.evidenceBlockIds||[]}
function needNote(field:Field){
  if(field.type==='table')return true
  const d=task.value?.result?.draft?.[field.code]
  return !d||d.status!=='found'||d.issues.length>0||!d.evidenceBlockIds?.length||values.value[field.code]?.trim()!==(d.rawValue||'')
}
async function review(){await run(async()=>{
  if(!task.value||!confirmed.value)throw new Error('请先确认已逐项核对原文')
  await api<Task>('/tasks/'+task.value.id+'/review','POST',{confirmed:confirmed.value,values:Object.fromEntries(visibleFields.value.map(f=>[f.code,f.type==='table'?(tableRows.value[f.code]||[]).map(row=>Object.fromEntries((f.children||[]).map(c=>[c.code,row[c.code]?.trim()||null]))):values.value[f.code]?.trim()||null])),notes:notes.value})
  await openTask(task.value.id);await loadTasks();notice.value='审核通过，已持久化入库'
})}
async function exportExcel(id:string){await run(async()=>{
  const response=await fetch('/api/tasks/'+id+'/export.xlsx');if(!response.ok)throw new Error('Excel 导出失败');const url=URL.createObjectURL(await response.blob());const a=document.createElement('a');a.href=url;a.download='form-agent-'+id+'.xlsx';a.click();setTimeout(()=>URL.revokeObjectURL(url),1000)
})}
async function exportRecord(id:string){await run(async()=>{
  const response=await fetch('/api/tasks/'+id+'/export')
  if(!response.ok)throw new Error('导出失败')
  const url=URL.createObjectURL(await response.blob())
  const a=document.createElement('a');a.href=url;a.download='form-agent-'+id+'.json';a.click();setTimeout(()=>URL.revokeObjectURL(url),1000)
})}
function navigate(id:typeof step.value){if(id!=='review'){eventSource?.close();eventSource=undefined}step.value=id;error.value='';notice.value='';if(id==='records')void run(loadTasks)}
</script>
<template>
  <div class="shell">
    <aside class="sidebar">
      <div class="logo">FA <span>FormAgent</span></div><small>DOCUMENT INTELLIGENCE</small>
      <nav><button v-for="tab in titles" :key="tab.id" :class="{active:step===tab.id}" @click="navigate(tab.id)">{{tab.label}}</button></nav>
      <div class="side-bottom">全 GLM · Schema 驱动<br><small>仅限开发测试 / 脱敏数据</small></div>
    </aside>
    <main>
      <header><div><span class="eyebrow">工作空间 / 文档结构化</span><h1>{{titles.find(t=>t.id===step)?.label.slice(3)}}</h1></div><span class="pill">V1.5 Medical Readiness RC · 本地工作台</span></header>
      <el-alert v-if="error" :title="error" type="error" show-icon :closable="false" class="message"/>
      <el-alert v-if="notice" :title="notice" type="success" show-icon :closable="false" class="message"/>
      <MedicalAdmin v-if="step==='medicalAdmin'"/>
      <MedicalWorkspace v-else-if="step==='medical'"/>
      <template v-else-if="step==='form'">
        <section class="panel">
          <div class="section-title"><div><h2>动态表单设计</h2><p>配置字段语义，发布后由程序自动生成提取 Prompt 与 JSON Schema。</p></div><el-button :disabled="busy" @click="addField">＋ 添加字段</el-button></div>
          <div class="actions"><el-button @click="run(listDrafts)">加载草稿列表</el-button><el-select v-model="draftId" @change="draftRevision=0" placeholder="选择已保存草稿"><el-option v-for="d in savedDrafts" :key="d.id" :label="d.schema.name+' · R'+d.revision" :value="d.id"/></el-select><el-button :disabled="!draftId" @click="loadDraft">打开</el-button><el-button @click="draftId='';draftRevision=0">另存新草稿</el-button><el-button type="primary" @click="saveDraft">保存草稿</el-button></div><div class="two"><label>表单名称<el-input v-model="schema.name"/></label><label>表单编码<el-input v-model="schema.formKey"/></label></div>
          <div class="two"><label>行业<el-input v-model="schema.domain" placeholder="如 medical、contract"/></label><label>表单级提取规则<el-input v-model="schema.extractionRules" placeholder="例如同一次检查事件"/></label></div>
          <div v-for="(f,i) in schema.fields" :key="i" class="field-card">
            <div class="field-head"><strong>字段 {{i+1}}</strong><div><el-button size="small" :disabled="i===0" @click="moveField(i,-1)">上移</el-button><el-button size="small" :disabled="i===schema.fields.length-1" @click="moveField(i,1)">下移</el-button><el-button size="small" type="danger" plain @click="schema.fields.splice(i,1)">删除</el-button></div></div>
            <div class="field-grid">
              <label>名称<el-input v-model="f.label"/></label><label>编码<el-input v-model="f.code"/></label>
              <label>类型<el-select v-model="f.type"><el-option label="文本" value="string"/><el-option label="数值" value="decimal"/><el-option label="整数" value="integer"/><el-option label="日期" value="date"/><el-option label="枚举" value="enum"/><el-option label="重复子表" value="table"/></el-select></label>
              <label>标准单位<el-input :model-value="f.unit||''" @update:model-value="f.unit=$event"/></label>
              <label>识别别名（逗号分隔）<el-input :model-value="f.aliases.join(',')" @update:model-value="f.aliases=$event.split(/[,，]/)"/></label>
              <label>提取语义<el-input v-model="f.description"/></label>
              <label v-if="f.type==='enum'">选项（逗号分隔）<el-input :model-value="f.options.join(',')" @update:model-value="f.options=$event.split(/[,，]/)"/></label>
              <label>排除关键词（逗号分隔）<el-input :model-value="(f.excludeKeywords||[]).join(',')" @update:model-value="f.excludeKeywords=$event.split(/[,，]/).filter(Boolean)"/></label>
              <label>文档区域<el-input v-model="f.section"/></label>
              <label>候选选择策略<el-input v-model="f.selectionStrategy"/></label><label v-if="schema.domain==='medical'">医学概念编码<el-input v-model="f.medicalConcept" placeholder="CREATININE_SERUM"/></label><label v-if="schema.domain==='medical'">CRF 映射值<el-select v-model="f.medicalValue"><el-option label="标准数值（仅等值）" value="quantity"/><el-option label="原始值（保留比较符）" value="raw"/><el-option label="比较符" value="comparator"/><el-option label="单位" value="unit"/><el-option label="定性值" value="qualitative"/></el-select></label>
              <label>依赖分组（同组共同提取）<el-input v-model="f.group"/></label>
              <el-checkbox v-model="f.required">必填字段</el-checkbox>
            </div>
            <div v-if="f.type==='table'" class="field-card"><strong>子表列配置</strong><el-button size="small" @click="addColumn(f)">添加列</el-button><div v-for="(col,j) in f.children" :key="j" class="field-grid"><label>列名称<el-input v-model="col.label"/></label><label>列编码<el-input v-model="col.code"/></label><label>类型<el-select v-model="col.type"><el-option label="文本" value="string"/><el-option label="数值" value="decimal"/><el-option label="整数" value="integer"/><el-option label="日期" value="date"/><el-option label="枚举" value="enum"/></el-select></label><label>单位<el-input :model-value="col.unit||''" @update:model-value="col.unit=$event"/></label><label>提取描述<el-input v-model="col.description"/></label><label v-if="col.type==='enum'">选项<el-input :model-value="col.options.join(',')" @update:model-value="col.options=$event.split(/[,，]/)"/></label><el-checkbox v-model="col.required">必填</el-checkbox><el-button size="small" @click="f.children?.splice(j,1)">删除列</el-button></div></div>
          </div>
          <div class="actions"><el-button @click="schema={formKey:'blood_count',name:'血常规采集表',fields:sampleFields()}">加载示例</el-button><el-button type="primary" :loading="busy" @click="publish">发布表单版本 →</el-button></div>
        </section>
        <section class="panel">
          <h2>AI Form Copilot</h2><p>多轮对话生成配置建议。确认差异后仅更新草稿，不直接发布。Mock 模式仅演示流程。</p>
          <div v-for="(m,i) in copilotHistory" :key="i" class="evidence"><small>{{m.role==='user'?'你':'AI 助手'}}</small>{{m.content}}</div>
          <el-input type="textarea" :rows="3" v-model="copilotInput" placeholder="例如：区分血肌酐与尿肌酐，缺失时待审核"/>
          <div class="actions"><el-button type="primary" :loading="busy" :disabled="!!proposal" @click="sendCopilot">生成建议</el-button><el-button :loading="busy" @click="previewPrompt">预览动态 Prompt</el-button></div>
          <div v-if="proposal" class="field-card"><h2>待确认配置变更</h2>
            <div v-for="d in diff" :key="d.path" class="evidence"><strong>{{d.path}}</strong><p>原：{{d.before}}</p><p>新：{{d.after}}</p></div>
            <div class="actions"><el-button :loading="busy" @click="rejectProposal">拒绝</el-button><el-button type="primary" :loading="busy" @click="applyProposal">确认应用到草稿</el-button></div>
          </div>
          <pre v-if="promptPreview" class="prompt-preview">{{promptPreview}}</pre>
        </section>
        <section class="panel"><h2>已发布表单</h2><el-select v-model="selectedId" placeholder="选择历史版本"><el-option v-for="f in forms" :key="f.id" :label="f.schema.name+' · V'+f.version" :value="f.id"/></el-select><div class="actions"><el-button :disabled="!chosenForm" @click="editSelected">复制为新版本</el-button><el-button :disabled="!chosenForm" @click="step='extract'">使用该版本</el-button></div></section>
      </template>
      <template v-else-if="step==='extract'">
        <section class="panel"><h2>选择表单版本</h2><el-select v-model="selectedId" placeholder="请先发布表单"><el-option v-for="f in forms" :key="f.id" :label="f.schema.name+' · V'+f.version" :value="f.id"/></el-select>
          <div v-if="chosenForm" class="chips"><span v-for="f in chosenForm.schema.fields" :key="f.code">{{f.label}}<b v-if="f.required"> *</b></span></div>
        </section>
        <section class="panel"><h2>文档采集</h2><p>Mock 模式支持示例文本；真实图片或 PDF 需要启用标准 GLM API，产生模型费用。</p>
          <el-radio-group v-model="sourceMode"><el-radio-button value="text">OCR 文本 / Mock</el-radio-button><el-radio-button value="file">上传图片或 PDF</el-radio-button></el-radio-group>
          <div class="source"><el-input v-if="sourceMode==='text'" v-model="documentText" type="textarea" :rows="10" placeholder="录入脱敏 OCR 文本"/>
          <div v-else class="drop"><input type="file" accept="image/png,image/jpeg,application/pdf" @change="selectFile"><p>{{filename||'最大 10MB · PNG / JPG / PDF'}}</p><img v-if="fileData.startsWith('data:image/')" :src="fileData" class="preview" alt="上传图片预览"></div></div>
          <div class="actions"><el-button type="primary" :disabled="loadingFile" :loading="busy" @click="extract">执行 AI 结构化提取 →</el-button></div>
        </section>
      </template>
      <template v-else-if="step==='review'">
        <section v-if="!task" class="panel"><h2>暂无审核任务</h2><el-button @click="step='extract'">开始采集</el-button></section>
        <template v-else>
          <section class="panel compact"><div class="section-title"><div><h2>{{activeForm?.schema.name}} · V{{activeForm?.version}}</h2><p>{{task.id}} · {{task.result?.mode||'任务'}}</p></div><span class="pill">{{statuses[task.status]||task.status}}</span></div>
          <p v-if="task.result?.metrics">耗时 {{task.result.metrics.durationMs}} ms · OCR 缓存 {{task.result.metrics.ocrCacheHit?'命中':'未命中'}} · {{task.result.metrics.promptVersion}}</p><p v-if="task.result?.error" class="warn">{{task.result.error}}</p><el-button v-if="['PENDING','RUNNING'].includes(task.status)" :loading="busy" @click="run(()=>openTask(task!.id))">刷新任务</el-button><el-button v-if="task.status==='FAILED'" :loading="busy" @click="retryTask">确认重试</el-button><el-button v-if="task.status==='PENDING'" :loading="busy" @click="cancelTask">取消排队</el-button></section>
          <div v-if="task.result?.draft" class="review-grid">
            <section class="panel"><h2>原始文档及 OCR 证据</h2><img v-if="task.input.imageDataUri.startsWith('data:image/')" :src="task.input.imageDataUri" class="preview" alt="原始文档">
              <a v-if="task.input.imageDataUri.startsWith('data:application/pdf')" :href="task.input.imageDataUri" :download="task.input.filename||'document.pdf'">下载原始 PDF 核对</a>
              <div v-for="b in task.result.evidence" :key="b.id" :class="['evidence',{highlight:selectedEvidence.includes(b.id)}]"><small>{{b.id}} · {{b.page?'第 '+b.page+' 页':'页码未知'}}</small><div>{{b.text}}</div></div>
              <p>当前支持证据块高亮，原图精确坐标叠加待校准。</p>
            </section>
            <section class="panel"><h2>结构化字段审核</h2>
              <div v-for="f in visibleFields" :key="f.code" class="review-field">
                <div class="field-head"><strong>{{f.label}} <b v-if="f.required">*</b></strong><el-button size="small" @click="evidenceFor(f.code)">定位证据</el-button></div>
                <el-button v-if="f.type!=='table' && task.status==='REVIEW' && task.result?.mode==='live' && task.input.imageDataUri.startsWith('data:image/')" size="small" :loading="busy" @click="inspectVision(f.code)">GLM 视觉复核（原图）</el-button>
                <div v-if="visionSuggestions[f.code]" class="evidence"><small>视觉建议（未自动回填）</small>{{visionSuggestions[f.code].status}} · {{visionSuggestions[f.code].rawValue??'未确认'}} {{visionSuggestions[f.code].rawUnit||''}}<div>{{visionSuggestions[f.code].quote}}</div></div>
                <p class="raw">AI 原值：{{task.result.draft?.[f.code]?.rawValue??'未提取'}} {{task.result.draft?.[f.code]?.rawUnit||''}} · 目标单位 {{f.unit||'无'}}</p>
                <div v-if="task.result.draft?.[f.code]?.issues?.length" class="warn">{{task.result?.draft?.[f.code]?.issues.join(' / ')}}</div>
                <div v-if="f.type==='table'" class="table-review"><div v-for="(row,i) in tableRows[f.code]" :key="i" class="field-card"><div class="field-head"><strong>第 {{i+1}} 行</strong><el-button v-if="task.status==='REVIEW'" size="small" type="danger" plain @click="removeReviewRow(f.code,i)">删除</el-button></div><div class="field-grid"><label v-for="col in f.children" :key="col.code">{{col.label}}<el-select v-if="col.type==='enum'" :model-value="row[col.code]||''" clearable :disabled="task.status!=='REVIEW'" @update:model-value="row[col.code]=$event||null"><el-option v-for="o in col.options" :key="o" :label="o" :value="o"/></el-select><el-input v-else :model-value="row[col.code]||''" :disabled="task.status!=='REVIEW'" @update:model-value="row[col.code]=$event||null"/><el-button size="small" @click="tableCellEvidence(f.code,i,col.code)">原始位置证据</el-button></label></div></div><el-button v-if="task.status==='REVIEW'" size="small" @click="addReviewRow(f)">＋ 添加审核行</el-button><p>添加、删除、排序或修改行后，必须核对原文并填写整表审核说明。证据按钮对应 AI 原始行索引，调整行后请以原文为准。</p></div><el-select v-else-if="f.type==='enum'" v-model="values[f.code]" clearable :disabled="task.status!=='REVIEW'"><el-option v-for="o in f.options" :key="o" :label="o" :value="o"/></el-select>
                <el-input v-else v-model="values[f.code]" :disabled="task.status!=='REVIEW'" placeholder="请输入核对后的值"/>
                <label v-if="task.status==='REVIEW'">修正/异常说明{{needNote(f)?'（必填）':''}}<el-input v-model="notes[f.code]" placeholder="依据原文说明修正原因"/></label>
              </div>
              <template v-if="task.status==='REVIEW'"><el-checkbox v-model="confirmed">已逐项核对文档，确认审核结果</el-checkbox><div class="actions"><el-button type="primary" :disabled="!confirmed" :loading="busy" @click="review">确认审核并入库</el-button></div></template>
              <div v-if="task.status==='COMPLETED'" class="actions"><el-button type="primary" :loading="busy" @click="exportRecord(task.id)">导出 JSON</el-button><el-button :loading="busy" @click="exportExcel(task.id)">导出 Excel</el-button></div>
            </section>
          </div>
        </template>
      </template>
      <template v-else>
        <section class="panel"><div class="section-title"><h2>采集任务与结构化记录</h2><div class="toolbar"><el-select v-model="filter" @change="run(loadTasks)" style="width:140px"><el-option label="全部状态" value=""/><el-option v-for="(v,k) in statuses" :key="k" :label="v" :value="k"/></el-select><el-button :loading="busy" @click="run(loadTasks)">刷新</el-button></div></div>
          <el-table :data="tasks" empty-text="暂无采集记录"><el-table-column prop="formName" label="表单" min-width="140"/><el-table-column prop="version" label="版本" width="75"/><el-table-column label="状态" width="100"><template #default="{row}">{{statuses[row.status]}}</template></el-table-column><el-table-column label="创建时间" min-width="180"><template #default="{row}">{{new Date(row.createdAt).toLocaleString()}}</template></el-table-column><el-table-column label="操作" width="205"><template #default="{row}"><el-button link type="primary" @click="run(()=>openTask(row.id))">查看</el-button><el-button v-if="row.status==='COMPLETED'" link type="primary" @click="exportRecord(row.id)">JSON</el-button><el-button v-if="row.status==='COMPLETED'" link type="primary" @click="exportExcel(row.id)">Excel</el-button></template></el-table-column></el-table>
        </section>
      </template>
    </main>
  </div>
</template>
<style>
*{box-sizing:border-box}body{margin:0;background:#f2f5f7;color:#172c3b;font-family:system-ui,-apple-system,sans-serif;font-size:14px}.shell{display:flex;min-height:100vh}.sidebar{width:220px;flex-shrink:0;background:#15323a;color:#dce9eb;padding:25px 18px;display:flex;flex-direction:column;gap:14px}.logo{font-size:23px;font-weight:800;color:#7ee0c5;white-space:nowrap}.logo span{color:#fff;font-size:20px}.sidebar small{font-size:10px;letter-spacing:1px;color:#a3b9c0}.sidebar nav{display:grid;gap:8px;margin-top:26px}.sidebar button{border:0;text-align:left;padding:13px;background:transparent;color:inherit;border-radius:6px;cursor:pointer;font-size:14px}.sidebar button.active{background:#286354;color:#fff}.side-bottom{margin-top:auto;font-size:12px;line-height:1.9}main{padding:28px;max-width:1300px;width:100%;min-width:0}header,.section-title,.field-head,.toolbar{display:flex;align-items:center;justify-content:space-between;gap:12px}header{margin-bottom:22px}.eyebrow{font-size:12px;color:#71838c}h1{font-size:29px;margin:5px 0}h2{font-size:17px;margin:0 0 8px}p{color:#637883;font-size:13px;line-height:1.6;margin:5px 0 14px}.pill{border:1px solid #c7d8d7;padding:6px 11px;border-radius:20px;color:#31645d;font-size:12px;white-space:nowrap}.panel{background:white;border:1px solid #dce5e9;border-radius:9px;padding:20px;margin-bottom:16px;min-width:0}.two{display:grid;grid-template-columns:1fr 1fr;gap:14px;margin:16px 0}.field-card{border:1px solid #e0e7eb;border-radius:7px;padding:14px;margin:12px 0}.field-grid{display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:12px;margin-top:14px}label{display:grid;gap:5px;font-size:12px;color:#536975}.actions{display:flex;justify-content:flex-end;gap:8px;margin-top:18px}.chips{display:flex;flex-wrap:wrap;gap:8px;margin-top:14px}.chips span{background:#e8f4f0;color:#356e5f;padding:5px 9px;border-radius:5px}.source{margin-top:18px}.drop{padding:22px;border:1px dashed #a5b9c2;border-radius:7px}.preview{display:block;max-width:100%;max-height:420px;margin:12px auto;object-fit:contain}.review-grid{display:grid;grid-template-columns:1fr 1fr;gap:16px;align-items:start}.evidence{white-space:pre-wrap;overflow-wrap:anywhere;border:1px solid #e2e8ec;padding:10px;margin:8px 0;border-radius:6px;line-height:1.7}.evidence small{display:block;color:#6b7d88}.evidence.highlight{background:#fff4cb;border-color:#d6a52f}.review-field{padding:12px 0;border-bottom:1px solid #e4e9ec;display:grid;gap:8px}.raw{margin:0}.warn{color:#9e4b10;background:#fff0e0;padding:7px;border-radius:4px;overflow-wrap:anywhere}.message{margin-bottom:12px}.prompt-preview{white-space:pre-wrap;overflow-wrap:anywhere;max-height:360px;overflow:auto;background:#f4f6f8;padding:12px;font-size:12px}b{color:#a45a2b}.el-select{width:100%}@media(max-width:900px){.sidebar{width:160px}.logo span{font-size:15px}.field-grid{grid-template-columns:1fr 1fr}.review-grid{grid-template-columns:1fr}}@media(max-width:600px){.shell{display:block}.sidebar{width:100%;padding:12px}.sidebar nav{display:flex;flex-wrap:wrap;margin:0}.side-bottom{display:none}main{padding:14px}.two,.field-grid{grid-template-columns:1fr}.section-title{flex-wrap:wrap}.pill{white-space:normal}}
</style>
