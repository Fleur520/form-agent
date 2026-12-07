<script setup lang="ts">
import {ref,onMounted} from 'vue'
type Account={username:string;role:string;enabled:boolean}
type Project={id:string;code:string;name:string}
type Policy={cloud_allowed:boolean;valid_until?:string;purpose:string;batch_retention_days:number}
const accounts=ref<Account[]>([]),projects=ref<Project[]>([]),members=ref<Account[]>([])
const project=ref(''),username=ref(''),password=ref(''),role=ref('collector'),member=ref('')
const cloud=ref(false),expiry=ref(''),purpose=ref('Synthetic research development'),retention=ref(30),synthetic=ref(false)
const eligible=ref<number|null>(null),usage=ref<Record<string,unknown>[]>([])
const rates=ref<Record<string,unknown>[]>([]),rateModel=ref(''),rateEndpoint=ref('chat/completions'),inputRate=ref(''),outputRate=ref('')
async function saveRate(){await run(async()=>{await api('/admin/model-usage/rates','POST',{model:rateModel.value,endpoint:rateEndpoint.value,inputCnyPerMillion:inputRate.value,outputCnyPerMillion:outputRate.value});await load();notice.value='估算单价已保存'})}
const busy=ref(false),error=ref(''),notice=ref('')
async function api<T>(path:string,method='GET',body?:unknown):Promise<T>{
 const res=await fetch('/api'+path,{method,headers:body===undefined?undefined:{'Content-Type':'application/json'},body:body===undefined?undefined:JSON.stringify(body)})
 if(!res.ok)throw new Error('请求失败 HTTP '+res.status+'；请确认管理员账号及鉴权配置')
 return await res.json() as T
}
async function run(fn:()=>Promise<void>){if(busy.value)return;busy.value=true;error.value='';notice.value='';try{await fn()}catch(e){error.value=e instanceof Error?e.message:'操作失败'}finally{busy.value=false}}
async function load(){accounts.value=await api<Account[]>('/admin/medical/accounts');projects.value=await api<Project[]>('/medical/projects');usage.value=await api<Record<string,unknown>[]>('/admin/model-usage');rates.value=await api<Record<string,unknown>[]>('/admin/model-usage/rates')}
async function loadPolicy(){
 if(!project.value)return
 members.value=await api<Account[]>('/admin/medical/projects/'+project.value+'/members')
 const p=await api<Policy>('/admin/medical/projects/'+project.value+'/policy')
 cloud.value=p.cloud_allowed;purpose.value=p.purpose||'Synthetic research development';retention.value=p.batch_retention_days
 expiry.value=p.valid_until?new Date(p.valid_until).toISOString():''
 synthetic.value=false;eligible.value=null
}
async function create(){await run(async()=>{try{await api('/admin/medical/accounts','POST',{username:username.value,role:role.value,password:password.value});username.value='';notice.value='账号已创建';accounts.value=await api<Account[]>('/admin/medical/accounts')}finally{password.value=''}})}
async function toggle(a:Account){await run(async()=>{if(!window.confirm('确认修改账号启用状态？'))return;await api('/admin/medical/accounts/'+a.username+'/enabled','PUT',{enabled:!a.enabled});await load();await loadPolicy()})}
async function grant(){await run(async()=>{if(!project.value||!member.value)return;await api('/admin/medical/projects/'+project.value+'/members/'+member.value,'PUT');await loadPolicy()})}
async function revoke(a:Account){await run(async()=>{if(!window.confirm('撤销该账号项目权限？'))return;await api('/admin/medical/projects/'+project.value+'/members/'+a.username,'DELETE');await loadPolicy()})}
async function savePolicy(){await run(async()=>{if(!project.value)return;await api('/admin/medical/projects/'+project.value+'/policy','PUT',{cloudAllowed:cloud.value,validUntil:expiry.value,purpose:purpose.value,batchRetentionDays:retention.value,syntheticOnlyConfirmed:synthetic.value});await loadPolicy();notice.value='项目策略已更新'})}
async function preview(){await run(async()=>{if(!project.value)return;const p=await api<{eligibleBatchCopies:number}>('/admin/medical/projects/'+project.value+'/policy/retention-preview');eligible.value=p.eligibleBatchCopies})}
async function purge(){await run(async()=>{if(!project.value||eligible.value===null||!window.confirm('仅删除符合保留期限的终态批次源副本，操作不可撤销。确认？'))return;const p=await api<{purged:number}>('/admin/medical/projects/'+project.value+'/policy/purge-batch-copies','POST',{confirmed:true});eligible.value=null;notice.value='已清理 '+p.purged+' 条副本'})}
onMounted(()=>run(load))
</script>
<template>
 <section class="panel"><h2>医疗治理 · 管理员</h2><p>仅合成数据测试；启用鉴权后使用管理员身份。账号凭据不保存到浏览器持久存储。</p>
 <el-alert v-if="error" :title="error" type="error" :closable="false"/><el-alert v-if="notice" :title="notice" type="success" :closable="false"/>
 <el-button :loading="busy" @click="run(load)">刷新</el-button>
 <h3>独立账号</h3><div class="admin-grid"><el-input v-model="username" placeholder="账号编码"/><el-select v-model="role"><el-option v-for="r in ['collector','reviewer','viewer']" :key="r" :label="r" :value="r"/></el-select><el-input v-model="password" type="password" placeholder="至少16字符" autocomplete="new-password"/><el-button :loading="busy" :disabled="password.length<16||!username" @click="create">创建</el-button></div>
 <el-table :data="accounts"><el-table-column prop="username" label="账号"/><el-table-column prop="role" label="角色"/><el-table-column prop="enabled" label="启用"/><el-table-column label="操作"><template #default="{row}"><el-button link @click="toggle(row)">{{row.enabled?'禁用':'启用'}}</el-button></template></el-table-column></el-table></section>
 <section class="panel"><h2>项目授权与数据策略</h2><el-select v-model="project" placeholder="选择科研项目" @change="run(loadPolicy)"><el-option v-for="p in projects" :key="p.id" :label="p.name+' '+p.code" :value="p.id"/></el-select>
 <template v-if="project"><h3>项目成员</h3><div class="admin-grid"><el-select v-model="member" placeholder="选择账号"><el-option v-for="a in accounts.filter(x=>x.enabled)" :key="a.username" :label="a.username" :value="a.username"/></el-select><el-button @click="grant" :disabled="!member">授权</el-button></div><el-table :data="members"><el-table-column prop="username" label="成员"/><el-table-column prop="role" label="角色"/><el-table-column label="操作"><template #default="{row}"><el-button link type="danger" @click="revoke(row)">撤销</el-button></template></el-table-column></el-table>
 <h3>合成数据云端传输授权</h3><el-checkbox v-model="cloud">允许项目调用云端 GLM（仍须全局开关）</el-checkbox><div class="admin-grid"><label>用途<el-input v-model="purpose"/></label><label>有效期（ISO 带时区）<el-input v-model="expiry" placeholder="2026-12-31T00:00:00+08:00"/></label><label>批次副本保留天数<el-input-number v-model="retention" :min="1" :max="365"/></label></div><el-checkbox v-model="synthetic">确认仅限合成数据，非真实病历传输许可</el-checkbox><div class="actions"><el-button type="primary" :disabled="cloud&&!synthetic" :loading="busy" @click="savePolicy">保存策略</el-button></div>
 <h3>批次临时副本清理</h3><p>仅清理超过保留期限的已结束批次输入副本。报告原件、审核数据、CRF、日志、备份不在清理范围。</p><el-button @click="preview">预览清理数量</el-button><span v-if="eligible!==null"> {{eligible}} 条</span><el-button type="danger" :disabled="eligible===null||eligible===0" @click="purge">确认清理</el-button></template></section>
 <section class="panel"><h2>模型运行监控 · 最近7天</h2><p>服务商返回用量才计入统计；未知用量单独计数，不代表实际账单。指标为所有模型调用汇总。</p><el-table :data="usage"><el-table-column prop="model" label="模型"/><el-table-column prop="endpoint" label="接口"/><el-table-column prop="calls" label="调用"/><el-table-column prop="failures" label="失败"/><el-table-column prop="p95_ms" label="P95 ms"/><el-table-column prop="input_tokens" label="输入Token"/><el-table-column prop="output_tokens" label="输出Token"/><el-table-column prop="unknown_usage" label="未知用量"/><el-table-column prop="priced_calls" label="可估算调用"/><el-table-column prop="estimated_cny" label="估算人民币"/></el-table><h3>可选模型单价（人民币 / 百万 Token）</h3><p>手工录入供应商适用价格；当前价格用于所选历史区间估算，不含其他计费项或折扣，不代表账单。无完整输入输出用量或无价格时不估算。</p><div class="admin-grid"><el-select v-model="rateEndpoint"><el-option label="文本/视觉" value="chat/completions"/><el-option label="OCR" value="layout_parsing"/></el-select><el-input v-model="rateModel" placeholder="实际模型ID"/><el-input v-model="inputRate" placeholder="输入单价"/><el-input v-model="outputRate" placeholder="输出单价"/><el-button :loading="busy" @click="saveRate">保存单价</el-button></div><el-table :data="rates"><el-table-column prop="model" label="模型"/><el-table-column prop="endpoint" label="接口"/><el-table-column prop="input_cny_per_million" label="输入单价"/><el-table-column prop="output_cny_per_million" label="输出单价"/></el-table></section>
</template>
<style scoped>.admin-grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(160px,1fr));gap:12px;margin:12px 0}.admin-grid label{display:grid;gap:6px}</style>
