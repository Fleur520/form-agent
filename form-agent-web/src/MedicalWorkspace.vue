<script setup lang="ts">
import { computed,onMounted,onUnmounted,ref } from 'vue'
type Entity={id:string;code:string;name?:string}
type Obs={rowId:string;name:string;rawValue:string;rawUnit:string;reference:string;flag:string;specimen:string;conceptCode:string|null;parsed:Record<string,unknown>;normalized:Record<string,unknown>|null;issues:string[];evidenceBlockIds:string[]}
type Report={id:string;status:string;revision:number;report_code:string|null;observed_at:string|null;analysis:{documentType:string;issues:string[];observations:Obs[];metadata:Record<string,{value:string|null;candidates:string[]}>;evidence:{id:string;text:string;page:number|null;bbox:number[]|null;bboxHint?:{roi:number[];providerWidth:number;providerHeight:number;coordinateSpace:string}}[];mode:string;ruleVersion:string;pageGroups?:{pages:number[];identity:(string|null)[];identityComplete:boolean}[]}}
type Summary={id:string;report_code:string|null;observed_at:string|null;status:string}
type Timeline={reportId:string;reportCode:string;observedAt:string;observation:Obs}
const projects=ref<Entity[]>([]),centers=ref<Entity[]>([]),subjects=ref<Entity[]>([])
const projectId=ref(''),centerId=ref(''),subjectId=ref('')
const projectCode=ref('DEMO'),projectName=ref('虚构科研项目'),centerCode=ref('CENTER01'),subjectCode=ref('DEMO01')
const currentSubject=computed(()=>subjects.value.find(x=>x.id===subjectId.value))
const report=ref<Report|null>(null),reports=ref<Summary[]>([]),timeline=ref<Timeline[]>([])
const synthetic=ref(false),confirmed=ref(false),busy=ref(false),error=ref(''),notice=ref('')
const selectedEvidence=ref<string[]>([]),notes=ref<Record<string,string>>({})
const concept=ref(''),strategy=ref('all'),baseline=ref('2026-12-01T08:30:00'),windowDays=ref(7)
type Visit={id:string;code:string;anchor_at:string}
type PublishedForm={id:string;version:number;schema:{name:string;domain?:string}}
type Crf={id:string;status:string;snapshot:{fields:Record<string,{value:unknown;status:string;source?:{reportId:string;observation:Obs}}>;schema:{fields:{code:string;label:string}[]}}}
type Batch={id:string;items:{id:string;ordinal:number;status:string;report_id:string|null;error:string|null}[]}
const visits=ref<Visit[]>([]),visitId=ref(''),visitCode=ref('BASELINE'),visitTime=ref('2026-12-01T08:30:00')
const formVersions=ref<PublishedForm[]>([]),formId=ref(''),crf=ref<Crf|null>(null),crfConfirmed=ref(false),sameReport=ref(false)
const batchInput=ref(''),batch=ref<Batch|null>(null),batchId=ref(''),batchHistory=ref<{id:string;created_at:string}[]>([])
let timer:ReturnType<typeof setInterval>|undefined
async function loadResearch(){
 if(!subjectId.value)return
 visits.value=await api<Visit[]>('/subjects/'+subjectId.value+'/visits')
 batchHistory.value=await api<{id:string;created_at:string}[]>('/batches/subjects/'+subjectId.value)
 const response=await fetch('/api/forms');if(!response.ok)throw new Error('读取已发布表单失败')
 const data=await response.json() as PublishedForm[]
 formVersions.value=data.filter(f=>f.schema.domain==='medical')
}
async function createVisit(){await run(async()=>{
 if(!subjectId.value)throw new Error('先选择受试者')
 const v=await api<{id:string}>('/subjects/'+subjectId.value+'/visits','POST',{code:visitCode.value,anchorAt:visitTime.value})
 await loadResearch();visitId.value=v.id;crf.value=null
})}
async function mapCrf(){await run(async()=>{
 if(!visitId.value||!formId.value)throw new Error('先选择访视和已发布医疗表单')
 if(sameReport.value&&report.value?.status!=='APPROVED')throw new Error('同报告模式需打开已审核报告')
 crf.value=await api<Crf>('/visits/'+visitId.value+'/crfs','POST',{formVersionId:formId.value,windowDays:windowDays.value,...(sameReport.value?{reportId:report.value?.id}:{})})
 crfConfirmed.value=false
})}
async function approveCrf(){await run(async()=>{if(crf.value&&crfConfirmed.value)crf.value=await api<Crf>('/crfs/'+crf.value.id+'/approve','POST',{confirmed:true})})}
async function discardCrf(){await run(async()=>{if(crf.value&&window.confirm('删除未审核的 CRF 快照？')){await api('/crfs/'+crf.value.id,'DELETE');crf.value=null;crfConfirmed.value=false}})}
async function submitBatch(){await run(async()=>{
 if(!subjectId.value||!synthetic.value)throw new Error('先选择受试者并确认虚构数据')
 const sources=batchInput.value.split(/\r?\n---\r?\n/).map(documentText=>({documentText:documentText.trim()})).filter(s=>s.documentText)
 if(!batchId.value)batchId.value=crypto.randomUUID()
 batch.value=await api<Batch>('/batches','POST',{batchId:batchId.value,subjectId:subjectId.value,syntheticConfirmed:true,sources})
 batchId.value='';await loadResearch()
})}
async function openBatch(id:string){await run(async()=>{batch.value=await api<Batch>('/batches/'+id)})}
async function refreshBatch(){if(batch.value)batch.value=await api<Batch>('/batches/'+batch.value.id)}
async function exportProject(){await run(async()=>{
 if(!projectId.value)throw new Error('先选择项目')
 const response=await fetch('/api/medical/projects/'+projectId.value+'/export.xlsx')
 if(!response.ok)throw new Error('导出失败')
 const url=URL.createObjectURL(await response.blob());const a=document.createElement('a');a.href=url;a.download='medical-'+projectId.value+'.xlsx';a.click();setTimeout(()=>URL.revokeObjectURL(url),1000)
})}
const pageNo=ref(1),pageImage=ref<{image:string;pageCount:number;page:number;width:number;height:number}|null>(null)
const roi=ref<number[]|null>(null),startPoint=ref<number[]|null>(null),activeRow=ref('')
const visual=ref<unknown>(null),qualityHistory=ref<unknown>(null)
const correction=ref<{name:string;rawValue:string;rawUnit:string;specimen:string;reference:string;flag:string;reason:string}|null>(null)
function resetQuality(){splitInput.value='';pageNo.value=1;pageImage.value=null;roi.value=null;startPoint.value=null;activeRow.value='';visual.value=null;correction.value=null;qualityHistory.value=null}
async function loadPage(){await run(async()=>{if(!report.value)return;pageImage.value=await api<{image:string;pageCount:number;page:number;width:number;height:number}>('/reports/'+report.value.id+'/page','POST',{page:pageNo.value});roi.value=null;startPoint.value=null;visual.value=null})}
function point(e:PointerEvent){const r=(e.currentTarget as HTMLElement).getBoundingClientRect();return [Math.max(0,Math.min(1,(e.clientX-r.left)/r.width)),Math.max(0,Math.min(1,(e.clientY-r.top)/r.height))]}
function beginRegion(e:PointerEvent){if(e.button!==0)return;startPoint.value=point(e);roi.value=null;(e.currentTarget as HTMLElement).setPointerCapture(e.pointerId)}
function moveRegion(e:PointerEvent){if(!startPoint.value)return;const [x,y]=point(e),[sx,sy]=startPoint.value;roi.value=[Math.min(x,sx),Math.min(y,sy),Math.max(x,sx),Math.max(y,sy)]}
function endRegion(e:PointerEvent){moveRegion(e);startPoint.value=null}
function chooseRow(o:Obs){activeRow.value=o.rowId;selectedEvidence.value=o.evidenceBlockIds;visual.value=null;correction.value={name:o.name,rawValue:o.rawValue,rawUnit:o.rawUnit,specimen:o.specimen,reference:o.reference,flag:o.flag,reason:''}}
async function inspectCrop(){await run(async()=>{if(!report.value||!activeRow.value||!roi.value||!pageImage.value)throw new Error('先选择检验行和原图区域');if(!window.confirm('确认虚构数据并调用付费 GLM 视觉模型？'))return;visual.value=await api('/reports/'+report.value.id+'/rows/'+activeRow.value+'/crop-review','POST',{page:pageImage.value.page,roi:roi.value,confirmed:true})})}
async function correctRow(){await run(async()=>{if(!report.value||!activeRow.value||!correction.value)return;if(!window.confirm('确认已人工核对原件并记录修正？'))return;const r=await api<Report>('/reports/'+report.value.id+'/rows/'+activeRow.value+'/correct','POST',{...correction.value,revision:report.value.revision,confirmed:true});setReport(r);notice.value='已重新标准化及质控，请重新审核'})}
async function loadQualityHistory(){await run(async()=>{if(report.value)qualityHistory.value=await api('/reports/'+report.value.id+'/quality-history')})}
const splitInput=ref('')
async function splitBatch(){await run(async()=>{
 if(!report.value||!synthetic.value)throw new Error('选择待审核 PDF 并确认虚构数据')
 const groups=splitInput.value.split(';').map(g=>g.trim().split(',').map(p=>Number(p.trim())))
 if(!groups.length||groups.some(g=>g.some(p=>!Number.isInteger(p)||p<1)))throw new Error('请输入页组，例如 1,2;3;4,5')
 if(!window.confirm('确认每组页码属于当前虚构受试者？拆分后会加入采集队列，live 模式可能付费。'))return
 batch.value=await api<Batch>('/reports/'+report.value.id+'/split-batch','POST',{groups,confirmed:true,syntheticConfirmed:true})
 await loadResearch()
})}
async function locateEvidence(){await run(async()=>{
 if(!report.value||!selectedEvidence.value.length)throw new Error('先选择证据')
 const candidates=report.value.analysis.evidence.filter(b=>selectedEvidence.value.includes(b.id)&&b.bboxHint&&b.page)
 if(candidates.length!==1)throw new Error('没有唯一可定位证据，使用人工选区')
 const b=candidates[0],hint=b.bboxHint!
 pageNo.value=b.page!
 const pg=await api<{image:string;pageCount:number;page:number;width:number;height:number}>('/reports/'+report.value.id+'/page','POST',{page:pageNo.value})
 pageImage.value=pg;roi.value=null
 if(Math.abs((pg.width/pg.height)/(hint.providerWidth/hint.providerHeight)-1)>0.01)throw new Error('页面比例不一致，禁止自动高亮')
 roi.value=hint.roi.slice();notice.value='OCR 候选区域已定位，请人工核对方向与内容'
})}
const source=ref<{type:string;content:string}|null>(null)
async function loadSource(){await run(async()=>{if(report.value)source.value=await api<{type:string;content:string}>('/reports/'+report.value.id+'/source')})}
const sample='检验报告\nSubject: DEMO01\nReport: LAB001\nCollected: 2026-12-01T08:30:00\nSpecimen: serum\nCREA | 1.2 | mg/dL | 0.6-1.2 | H | serum\neGFR | >90 | mL/min/1.73m² | | | serum\nK | 4.3 | mmol/L | 3.5-5.3 | | serum'
const documentText=ref(sample),file=ref(''),filename=ref(''),reading=ref(false)
async function api<T>(path:string,method='GET',body?:unknown):Promise<T>{
 const response=await fetch('/api/medical'+path,{method,headers:body?{'Content-Type':'application/json'}:undefined,body:body?JSON.stringify(body):undefined})
 const data=await response.json();if(!response.ok)throw new Error(data.detail||'操作失败');return data as T
}
async function run(fn:()=>Promise<void>){if(busy.value)return;busy.value=true;error.value='';notice.value='';try{await fn()}catch(e){error.value=e instanceof Error?e.message:'操作失败'}finally{busy.value=false}}
async function listProjects(){projects.value=await api<Entity[]>('/projects')}
async function chooseProject(){centerId.value='';subjectId.value='';centers.value=[];subjects.value=[];clearReport();if(projectId.value)centers.value=await api<Entity[]>('/projects/'+projectId.value+'/centers')}
async function chooseCenter(){subjectId.value='';subjects.value=[];clearReport();if(centerId.value)subjects.value=await api<Entity[]>('/centers/'+centerId.value+'/subjects')}
function clearReport(){resetQuality();visits.value=[];visitId.value='';crf.value=null;batch.value=null;batchId.value='';batchHistory.value=[];source.value=null;report.value=null;reports.value=[];timeline.value=[];confirmed.value=false;selectedEvidence.value=[];notes.value={}}
async function chooseSubject(){clearReport();if(subjectId.value){reports.value=await api<Summary[]>('/subjects/'+subjectId.value+'/reports');await loadResearch()}}
async function createProject(){await run(async()=>{const p=await api<{id:string}>('/projects','POST',{code:projectCode.value,name:projectName.value});await listProjects();projectId.value=p.id;await chooseProject()})}
async function createCenter(){await run(async()=>{if(!projectId.value)throw new Error('先选择项目');const c=await api<{id:string}>('/projects/'+projectId.value+'/centers','POST',{code:centerCode.value});await chooseProject();centerId.value=c.id;await chooseCenter()})}
async function createSubject(){await run(async()=>{if(!centerId.value)throw new Error('先选择中心');const s=await api<{id:string}>('/centers/'+centerId.value+'/subjects','POST',{code:subjectCode.value});await chooseCenter();subjectId.value=s.id;await chooseSubject()})}
function selectFile(event:Event){const el=event.target as HTMLInputElement;const f=el.files?.[0];file.value='';filename.value='';if(!f)return;if(!['image/png','image/jpeg','application/pdf'].includes(f.type)||f.size>10_000_000){error.value='仅支持10MB内 PNG/JPEG/PDF';return}reading.value=true;const reader=new FileReader();reader.onload=()=>{file.value=String(reader.result);filename.value=f.name;reading.value=false};reader.onerror=()=>{reading.value=false;error.value='读取失败'};reader.readAsDataURL(f)}
function setReport(r:Report){resetQuality();source.value=null;report.value=r;confirmed.value=false;notes.value={};selectedEvidence.value=[]}
async function analyze(){await run(async()=>{if(!subjectId.value||!synthetic.value)throw new Error('请选择受试者并确认仅使用虚构数据');const r=await api<Report>('/reports','POST',{subjectId:subjectId.value,documentText:file.value?'':documentText.value,imageDataUri:file.value,syntheticConfirmed:true});setReport(r);reports.value=await api<Summary[]>('/subjects/'+subjectId.value+'/reports');notice.value='分析完成，等待人工核对'})}
async function openReport(id:string){await run(async()=>setReport(await api<Report>('/reports/'+id)))}
async function approve(){await run(async()=>{if(!report.value||!confirmed.value)return;setReport(await api<Report>('/reports/'+report.value.id+'/approve','POST',{confirmed:true,notes:notes.value,revision:report.value.revision}));reports.value=await api<Summary[]>('/subjects/'+subjectId.value+'/reports');notice.value='已确认入库'})}
async function loadTimeline(){await run(async()=>{if(!subjectId.value)throw new Error('请选择受试者');const q=new URLSearchParams({strategy:strategy.value});if(concept.value.trim())q.set('concept',concept.value.trim());if(strategy.value==='closest'){q.set('baseline',baseline.value);q.set('windowDays',String(windowDays.value))}timeline.value=await api<Timeline[]>('/subjects/'+subjectId.value+'/timeline?'+q.toString())})}
function display(v:Record<string,unknown>|null){return v?JSON.stringify(v):'待审核'}
const blocked=computed(()=>!report.value||report.value.analysis.issues.length>0||report.value.analysis.observations.some(o=>o.issues.some(i=>!['verify_table_cell_association','verify_manual_source'].includes(i))))
onMounted(()=>{void run(listProjects);timer=setInterval(()=>{
 if(!busy.value&&batch.value?.items.some(i=>['PENDING','RUNNING'].includes(i.status)))void run(async()=>{await refreshBatch();if(subjectId.value)reports.value=await api<Summary[]>('/subjects/'+subjectId.value+'/reports')})
},2500)})
onUnmounted(()=>{if(timer)clearInterval(timer)})
</script>
<template>
 <section class="panel"><h2>医疗科研采集 · Medical Core</h2><p>仅供合成样本开发测试，不用于诊疗或真实患者数据。先建立项目、中心和虚构受试者。</p>
 <el-alert v-if="error" :title="error" type="error" :closable="false"/><el-alert v-if="notice" :title="notice" type="success" :closable="false"/>
 <div class="medical-grid">
  <div><label>科研项目</label><el-select v-model="projectId" @change="run(chooseProject)"><el-option v-for="p in projects" :key="p.id" :label="p.name||p.code" :value="p.id"/></el-select><el-input v-model="projectCode" placeholder="项目编码"/><el-input v-model="projectName" placeholder="项目名称"/><el-button :loading="busy" @click="createProject">创建项目</el-button></div>
  <div><label>研究中心</label><el-select v-model="centerId" @change="run(chooseCenter)"><el-option v-for="c in centers" :key="c.id" :label="c.code" :value="c.id"/></el-select><el-input v-model="centerCode" placeholder="中心编号"/><el-button :loading="busy" @click="createCenter">创建中心</el-button></div>
  <div><label>受试者</label><el-select v-model="subjectId" @change="run(chooseSubject)"><el-option v-for="s in subjects" :key="s.id" :label="s.code" :value="s.id"/></el-select><el-input v-model="subjectCode" placeholder="虚构受试者编号"/><el-button :loading="busy" @click="createSubject">创建受试者</el-button></div>
 </div></section>
 <section class="panel"><h2>检验报告分析</h2><p>当前受试者：{{currentSubject?.code||'未选择'}}。Mock 使用六列管道分隔文本；真实 GLM 模式须另行开启合成数据云端权限。</p>
 <el-button size="small" @click="documentText=sample;file='';filename=''">加载虚构报告</el-button><el-input v-model="documentText" type="textarea" :rows="10" :disabled="!!file"/>
 <input type="file" accept="image/png,image/jpeg,application/pdf" @change="selectFile"><span>{{filename}}</span><el-button v-if="file" @click="file='';filename=''">清除文件</el-button>
 <p>原图上传仅在显式开启合成样本云端权限后可用。系统无法保证自动脱敏。</p>
 <el-checkbox v-model="synthetic">确认输入全部为虚构数据，不含任何真实患者信息</el-checkbox>
 <div class="actions"><el-button type="primary" :loading="busy" :disabled="!synthetic||!subjectId||reading" @click="analyze">分析报告</el-button></div></section>
 <section v-if="report" class="panel"><h2>报告审核 · {{report.status}}</h2><p>{{report.analysis.documentType}} / {{report.analysis.mode}} / {{report.analysis.ruleVersion}}</p>
 <div v-if="report.analysis.issues.length" class="warn">{{report.analysis.issues.join(' / ')}}</div>
 <div v-for="(meta,k) in report.analysis.metadata" :key="k"><strong>{{k}}</strong>：{{meta.value||'未确认'}} <small>{{meta.candidates.join(' / ')}}</small></div>
 <div class="medical-review">
 <div><h3>原始报告及证据</h3><el-button size="small" @click="loadSource">查看原件</el-button><template v-if="source"><img v-if="source.content.startsWith('data:image/')" :src="source.content" class="preview" alt="虚构报告原图"/><a v-else-if="source.content.startsWith('data:application/pdf')" :href="source.content" download="medical-source.pdf">下载原始 PDF</a><pre v-else style="white-space:pre-wrap;overflow-wrap:anywhere">{{source.content}}</pre></template><div v-for="b in report.analysis.evidence" :key="b.id" :class="['evidence',{highlight:selectedEvidence.includes(b.id)}]"><small>{{b.id}} · {{b.page||'?'}}页</small><div>{{b.text}}</div></div></div>
 <div><h3>检验结果</h3><div v-for="o in report.analysis.observations" :key="o.rowId" class="field-card">
 <strong>{{o.name}} · {{o.conceptCode||'未映射'}}</strong><p>原始：{{o.rawValue}} {{o.rawUnit}} ｜ {{o.reference}} ｜ {{o.flag}} ｜ {{o.specimen}}</p><p>标准化：{{display(o.normalized)}}</p><p v-if="o.issues.length" class="warn">{{o.issues.join(' / ')}}</p>
 <el-button size="small" @click="selectedEvidence=o.evidenceBlockIds">查看证据</el-button><el-button v-if="report.status==='REVIEW'" size="small" @click="chooseRow(o)">选中复核/修正</el-button><el-input v-if="o.issues.length&&report.status==='REVIEW'" v-model="notes[o.rowId]" placeholder="核对说明"/></div></div></div>
 <section v-if="report" class="field-card"><h3>原件分页与人工区域定位</h3><p>仅在唯一证据有原始页面尺寸且渲染比例匹配时展示 OCR 候选位置，仍需人工核对。打开原件后拖选区域，使用与后端一致的归一化坐标。文本报告没有图像页。</p>
 <div class="actions"><el-input-number v-model="pageNo" :min="1" :max="pageImage?.pageCount||100"/><el-button :loading="busy" @click="loadPage">渲染原件页</el-button><el-button :loading="busy" @click="locateEvidence">定位 OCR 候选区域</el-button><el-button @click="loadQualityHistory">查看质控历史</el-button></div>
 <div v-if="pageImage" class="roi-image" @pointerdown="beginRegion" @pointermove="moveRegion" @pointerup="endRegion" @pointercancel="startPoint=null"><img :src="pageImage.image" draggable="false" alt="虚构报告页"/><div v-if="roi" class="roi-box" :style="{left:roi[0]*100+'%',top:roi[1]*100+'%',width:(roi[2]-roi[0])*100+'%',height:(roi[3]-roi[1])*100+'%'}"/></div>
 <p v-if="pageImage">第 {{pageImage.page}} / {{pageImage.pageCount}} 页 · 当前行 {{activeRow||'未选择'}}</p>
 <el-button v-if="report.status==='REVIEW'" :disabled="!roi||!activeRow||!pageImage" :loading="busy" @click="inspectCrop">GLM 局部视觉复核（付费）</el-button>
 <pre v-if="visual" class="quality-json">{{JSON.stringify(visual,null,2)}}</pre>
 <div v-if="correction&&report.status==='REVIEW'" class="field-card"><h3>人工修正 {{activeRow}}</h3><div class="medical-grid"><label>项目<el-input v-model="correction.name"/></label><label>原始值<el-input v-model="correction.rawValue"/></label><label>原始单位<el-input v-model="correction.rawUnit"/></label><label>标本<el-select v-model="correction.specimen"><el-option v-for="s in ['serum','plasma','urine','whole_blood','unknown']" :key="s" :label="s" :value="s"/></el-select></label><label>参考范围<el-input v-model="correction.reference"/></label><label>原始异常标记<el-input v-model="correction.flag"/></label></div><el-input v-model="correction.reason" placeholder="必填：核对原件及修改原因"/><el-button :disabled="!correction.reason.trim()" :loading="busy" @click="correctRow">保存修正并重新质控</el-button></div>
 <pre v-if="qualityHistory" class="quality-json">{{JSON.stringify(qualityHistory,null,2)}}</pre>
 <div v-if="report.analysis.pageGroups?.length"><h3>分页拆分候选</h3><p v-for="(g,i) in report.analysis.pageGroups" :key="i">页 {{g.pages.join(', ')}} · {{g.identity.join(' / ')}} · {{g.identityComplete?'身份候选完整':'身份未确认'}}（仅建议，不自动拆分入库）</p><template v-if="report.status==='REVIEW'"><el-input v-model="splitInput" placeholder="人工确认页组：1,2;3;4,5"/><el-button :disabled="!synthetic||!splitInput" :loading="busy" @click="splitBatch">拆分 PDF 并加入采集批次</el-button></template></div></section>
 <p v-if="blocked">存在阻断项：行级错误可人工核对后修正；身份或报告级错误仍需重新分析。不能强制入库。</p>
 <template v-if="report.status==='REVIEW'"><el-checkbox v-model="confirmed">已逐项核对身份、时间、原文结果、单位及行归属</el-checkbox><div class="actions"><el-button type="primary" :loading="busy" :disabled="blocked||!confirmed" @click="approve">确认入库</el-button></div></template></section>
 <section class="panel"><h2>报告记录</h2><el-table :data="reports"><el-table-column prop="report_code" label="报告号"/><el-table-column prop="observed_at" label="检验时间"/><el-table-column prop="status" label="状态"/><el-table-column label="操作"><template #default="{row}"><el-button link @click="openReport(row.id)">查看</el-button></template></el-table-column></el-table></section>
 <section class="panel"><h2>受试者检验时间轴</h2><div class="medical-grid"><el-input v-model="concept" placeholder="概念编码，如 CREATININE_SERUM"/><el-select v-model="strategy"><el-option label="全部" value="all"/><el-option label="首次" value="first"/><el-option label="最近" value="latest"/><el-option label="距基线最近" value="closest"/></el-select><el-button @click="loadTimeline" :loading="busy">查询已审核结果</el-button></div>
 <div v-if="strategy==='closest'" class="medical-grid"><label>基线时间（同一时区，ISO）<el-input v-model="baseline"/></label><label>前后窗口（天）<el-input-number v-model="windowDays" :min="0" :max="3650"/></label></div><el-table :data="timeline"><el-table-column prop="observedAt" label="时间"/><el-table-column prop="reportCode" label="报告"/><el-table-column prop="observation.conceptCode" label="指标"/><el-table-column label="标准化值"><template #default="{row}">{{display(row.observation.normalized)}}</template></el-table-column></el-table></section>
 <section class="panel"><h2>批量采集</h2><p>每批最多10份合成 OCR 文本，使用单独一行 --- 分隔。任务进入 PostgreSQL 队列，处理完成后仍需逐份审核。</p>
 <el-input v-model="batchInput" type="textarea" :rows="5" placeholder="报告一文本&#10;---&#10;报告二文本"/>
 <div class="actions"><el-button @click="batchInput=sample+'\n---\n'+sample.replace('LAB001','LAB002').replace('2026-12-01','2026-12-02')">加载两份示例</el-button><el-button :loading="busy" :disabled="!synthetic||!subjectId" type="primary" @click="submitBatch">提交批次</el-button></div>
 <el-select :model-value="batch?.id||''" placeholder="历史批次" @change="openBatch"><el-option v-for="b in batchHistory" :key="b.id" :label="b.created_at+' '+b.id.slice(0,8)" :value="b.id"/></el-select>
 <el-table v-if="batch" :data="batch.items"><el-table-column prop="ordinal" label="序号"/><el-table-column prop="status" label="状态"/><el-table-column prop="error" label="异常"/><el-table-column label="操作"><template #default="{row}"><el-button v-if="row.report_id" link @click="openReport(row.report_id)">审核报告</el-button></template></el-table-column></el-table>
 </section>
 <section class="panel"><h2>访视与 CRF 自动填充</h2><p>先在表单设计中发布 domain=medical 的表单，设置字段医学概念与目标单位。仅从已审核报告映射，选择距访视最近的候选；时间并列不自动选择。</p>
 <div class="medical-grid"><label>访视编号<el-input v-model="visitCode"/></label><label>访视时间 ISO<el-input v-model="visitTime"/></label><el-button @click="createVisit" :loading="busy">创建访视</el-button>
 <el-select v-model="visitId" placeholder="选择访视" @change="crf=null"><el-option v-for="v in visits" :key="v.id" :value="v.id" :label="v.code+' '+v.anchor_at"/></el-select>
 <el-select v-model="formId" placeholder="已发布医疗表单" @change="crf=null"><el-option v-for="f in formVersions" :key="f.id" :value="f.id" :label="f.schema.name+' V'+f.version"/></el-select><label>前后窗口（天）<el-input-number v-model="windowDays" :min="0" :max="3650"/></label></div>
 <el-checkbox v-model="sameReport">仅从当前已审核报告填充（同报告约束）</el-checkbox>
 <div class="actions"><el-button @click="run(loadResearch)">刷新表单与访视</el-button><el-button type="primary" :loading="busy" @click="mapCrf">生成/打开 CRF 快照</el-button></div>
 <template v-if="crf"><h3>CRF · {{crf.status}}</h3><div v-for="f in crf.snapshot.schema.fields" :key="f.code" class="field-card"><strong>{{f.label}}</strong><p>{{crf.snapshot.fields[f.code]?.value??'—'}} · {{crf.snapshot.fields[f.code]?.status}}</p><p v-if="crf.snapshot.fields[f.code]?.source">报告 {{crf.snapshot.fields[f.code].source?.reportId}} · 原始行 {{crf.snapshot.fields[f.code].source?.observation.rowId}}</p><el-button v-if="crf.snapshot.fields[f.code]?.source" size="small" @click="openReport(crf!.snapshot.fields[f.code].source!.reportId)">查看来源报告</el-button></div><template v-if="crf.status==='REVIEW'"><el-checkbox v-model="crfConfirmed">已核对所有来源和缺失字段</el-checkbox><div class="actions"><el-button @click="discardCrf">删除待审核快照</el-button><el-button type="primary" :disabled="!crfConfirmed" @click="approveCrf">确认 CRF</el-button></div></template></template>
 </section>
 <section class="panel"><h2>科研数据交付</h2><p>按项目导出已审核检验长表、各版本 CRF 横表、数据字典及字段溯源。所有单元格按文本输出以保留精度。</p><el-button :disabled="!projectId" :loading="busy" @click="exportProject">导出科研 Excel</el-button></section>
</template>
<style scoped>
.medical-grid{display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:12px;margin:12px 0}.medical-grid>div{display:grid;gap:8px}.medical-review{display:grid;grid-template-columns:1fr 1fr;gap:16px;align-items:start}.medical-review>div{min-width:0;overflow-wrap:anywhere}input[type=file]{margin:12px 0}@media(max-width:850px){.medical-grid,.medical-review{grid-template-columns:1fr}}
.roi-image{position:relative;max-width:800px;width:100%;touch-action:none;user-select:none;cursor:crosshair}.roi-image img{width:100%;display:block;pointer-events:none}.roi-box{position:absolute;border:2px solid #d58b13;background:#ffcc3340;pointer-events:none;box-sizing:border-box}.quality-json{white-space:pre-wrap;overflow-wrap:anywhere;max-height:300px;overflow:auto}</style>
