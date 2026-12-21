'use strict';
const $=id=>document.getElementById(id);
const native=window.Guard;
const box=$('txt');
const maxAnalysis=24000;
let importing='';
function hasTall(){return photos.some(p=>p.tall)}
function cancelImport(){
  if(!importing)return;
  $('cancelImport').disabled=true;
  native.cancelImport();
}
$('cancelImport').onclick=cancelImport;
let records=[], photos=[], pending='', listening=false, tab='start', from='start', timer, onConfirm;
try {records=JSON.parse(native.records()); $('remember').checked=native.remember()} catch (_) {}
function say(text){
  clearTimeout(timer); $('toast').textContent=text; $('toast').hidden=false;
  timer=setTimeout(()=>$('toast').hidden=true,4000);
}
function ask(title,text,action,callback){
  $('ask').textContent=title; $('notice').textContent=text; $('yes').textContent=action;
  onConfirm=callback; $('overlay').hidden=false; $('no').focus();
}
$('yes').onclick=()=>{ $('overlay').hidden=true; onConfirm() };
$('no').onclick=()=> $('overlay').hidden=true;
function switchTo(next){
  tab=next;
  document.querySelectorAll('main>section').forEach(s=>s.hidden=s.id!==next);
  document.querySelectorAll('nav button').forEach(b=>b.classList.toggle('active',b.dataset.view===(tab==='report'?from:tab)));
  if(tab==='past')historyList();
  window.scrollTo(0,0);
}
function back(){
  if(!$('overlay').hidden)$('no').click();
  else if(tab==='report')switchTo(from);
  else if(tab!=='start')switchTo('start');
  else if(listening)native.speech();
  else if(importing)cancelImport();
  else if(pending)say('请等待当前操作完成');
  else native.exit();
}
$('return').onclick=back;
document.querySelectorAll('nav button').forEach(b=>b.onclick=()=>switchTo(b.dataset.view));
function el(tag,cls,content){
  const n=document.createElement(tag);
  if(cls)n.className=cls;
  if(content!=null)n.textContent=content;
  return n;
}
function remember(){
  native.save(JSON.stringify(records));
}
$('remember').onchange=()=>{native.setRemember($('remember').checked);update()};
function update(){
  const any=!!photos.length;
  $('storage').textContent=$('remember').checked?'本机存储':'不留记录';
  const over=box.value.trim().length>maxAnalysis;
  $('size').textContent=box.value.length+' 字';
  $('size').classList.toggle('over',over);
  box.classList.toggle('expanded',box.value.length>200||box.value.split('\n',7).length>6);
  $('attached').hidden=!any;
  $('count').textContent=photos.length+' / 5 张 · '+(hasTall()?'长图本机识别':'AI 直接读图');
  $('guidance').textContent=over?'单次分析最多 24000 字，请分批发送':hasTall()?'本批截图仅在本机识别':any?'图片将与文字一起发送':'可用「我：」「对方：」区分发言人';
  box.placeholder=any?'可补充背景，例：右侧是我，左侧是对方。':'粘贴聊天记录，或添加截图、语音…';
  $('foot').textContent='确认后发送至 AI · '+($('remember').checked?'记录保存在本机':'不保存报告');
  $('micTitle').textContent=listening?'结束语音':'语音输入';
  $('micText').textContent=listening?'正在听…':'实时转文字';
  $('speak').classList.toggle('live',listening);
  $('action').textContent=pending||(hasTall()?'识别截图文字':'AI 解析');
  $('transfer').hidden=!importing;
  $('audio').disabled=!!pending||listening;
  document.querySelectorAll('nav button').forEach(b=>b.disabled=!!pending||listening);
  $('select').disabled=!!pending||listening||photos.length>=5;
  $('speak').disabled=!!pending;
  $('clear').disabled=$('go').disabled=$('extract').disabled=box.readOnly=!!pending||listening;
  document.querySelectorAll('.thumb button').forEach(b=>b.disabled=!!pending||listening);
}
box.oninput=update;
function paint(){
  const t=$('thumbs');t.textContent='';
  photos.forEach((p,i)=>{
    const frame=el('div','thumb'), img=el('img'), b=el('button');
    img.src=p.src;img.alt='截图 '+(i+1);
    b.setAttribute('aria-label','移除截图 '+(i+1));
    b.innerHTML='<svg><use href="#close"/></svg>';
    b.onclick=()=>{native.drop(p.id);photos.splice(i,1);paint()};
    frame.append(img,b);
    if(p.tall)frame.append(el('span','badge','长图'));
    t.append(frame);
  });
  update();
}
function clearImages(){photos.forEach(p=>native.drop(p.id));photos=[];paint()}
$('clear').onclick=()=>{
  if(photos.length||box.value)ask('清空对话内容？','将移除本次添加的图片和文字，历史记录不受影响。','清空',()=>{box.value='';clearImages()});
};
$('select').onclick=()=>{pending='读取截图中…';update();native.pick(5-photos.length)};
$('speak').onclick=()=>{native.speech()};
$('audio').onclick=()=>{pending='选择音频…';update();native.pickAudio()};
function ids(){return JSON.stringify(photos.map(p=>p.id))}
function begin(kind,label){
  importing=kind;
  pending=kind==='audio'?'音频转写中…':'提取文字中…';
  $('progress').textContent=label;
  $('cancelImport').disabled=false;
  $('processHint').textContent=kind==='audio'?'本机识别普通话，音频不上传':hasTall()?'含长图，按顺序在本机提取本批文字':'在本机提取文字，截图不上传';
  update();
}
function startOcr(){begin('image','正在读取截图…');native.extract(ids())}
$('extract').onclick=()=>{
  ask('仅提取文字？','在本机提取截图中的文字，成功后从本次输入移除图片。请核对文字和说话人，再进行 AI 解析。','提取文字',startOcr);
};
$('go').onclick=()=>{
  if(hasTall()){startOcr();return}
  const text=box.value.trim();
  if(text.length>maxAnalysis){say('文字已保留，请分成每次不超过 24000 字的内容再分析');return}
  if(!text&&!photos.length){say('请先添加聊天截图、语音或文字');return}
  const img=photos.length?'将发送 '+photos.length+' 张截图'+(text?'和输入的文字':'')+'。截图中的姓名和头像也会一起发送，请先遮挡隐私信息。':'仅发送输入框内的文字，请先去除个人信息。';
  ask('发送给 AI？',img+'\n服务商可能留存数据。'+($('remember').checked?'报告将保存在本机。':'本次不保存报告。'),'确认发送',()=>{
    pending='AI 正在解析…';update();native.analyze(text,ids());
  });
};
function appendText(data,message){
  const start=box.value.length;
  box.value=[box.value,data].filter(Boolean).join('\n');
  update();
  box.setSelectionRange(start,start);
  if(!start)box.scrollTop=0;
  say(box.value.trim().length>maxAnalysis?'转写已保留，超过 24000 字请分批分析':message);
}
function receive(type,data){
  if(type==='preparing'){listening=true;update();$('micTitle').textContent='取消';$('micText').textContent='模型加载中';return}
  if(type==='listening'){listening=true;update();return}
  if(type==='voiceEnd'){listening=false;update();return}
  if(type==='voice'){listening=false;appendText(data,'已添加语音文字');return}
  if(type==='voiceError'){listening=false;say(data);update();return}
  if(type==='progress'){
    if(!importing)begin('audio',data);
    else $('progress').textContent=data;
    return;
  }
  const wasImporting=!!importing;
  pending='';importing='';
  if(type==='cancelled'&&wasImporting)say('已取消，原内容已保留');
  if(type==='error')say(data);
  if(type==='photos'){
    photos=photos.concat(data);paint();
    if(data.length&&hasTall()){startOcr();return}
  }
  if(type==='audioText')appendText(data,'音频已转成文字，请核对内容和说话人');
  if(type==='text'){
    clearImages();
    appendText(data,'已提取文字并移除图片，请核对内容和说话人');
  }
  if(type==='result'){
    const r={at:Date.now(),text:box.value.trim(),images:photos.length,answer:data};
    if($('remember').checked){records.unshift(r);records.length=Math.min(50,records.length);remember()}
    display(r,'start');
  }
  update();
}
function summaryOf(r){
  const text=r.answer.summary||'';
  return r.legacy ? text.replace(/^[A-Za-z0-9._-]+ *· */,'AI · ') : text;
}
function level(r){
  const v=r.answer.level||'待核实';
  return el('span','level '+({'高风险':'high','中风险':'medium','低风险':'low'}[v]||''),v);
}
function dateOf(r){return r.legacy||new Date(r.at).toLocaleString('zh-CN',{hour12:false})}
function historyList(){
  const h=$('history');h.textContent='';$('purge').hidden=!records.length;
  records.forEach(r=>{
    const item=el('button','item panel'), head=el('div','row');
    head.append(level(r),el('small','',dateOf(r)));
    item.append(head,el('p','',summaryOf(r)||r.text));
    item.onclick=()=>display(r,'past');
    h.append(item);
  });
}
$('purge').onclick=()=>ask('删除全部历史记录？','删除后无法恢复。','全部删除',()=>{records=[];remember();historyList()});
function display(r,origin){
  from=origin;
  const a=r.answer, d=$('details');d.textContent='';
  $('stamp').textContent=dateOf(r)+(r.images?' · '+r.images+' 张截图':'');
  function card(title){
    const section=el('div','panel detail');section.append(typeof title==='string'?el('strong','',title):title);d.append(section);return section;
  }
  card(level(r)).append(el('p','',summaryOf(r)));
  const quotes=[];
  if(Array.isArray(a.signals)&&a.signals.length){
    const signals=card('重点关注');
    for(const s of a.signals){
      if(!s)continue;
      if(s.quote){signals.append(el('blockquote','',s.quote));quotes.push(String(s.quote))}
      if(s.reason)signals.append(el('p','',s.reason));
    }
  }
  if(a.advice)card('建议').append(el('p','',a.advice));
  if(a.reply)card('如何回复').append(el('p','',a.reply));
  function annotate(title,text){
    const n=el('p');card(title).append(n);
    const terms=quotes.filter(q=>q.length>=2&&text.includes(q)).sort((a,b)=>b.length-a.length);
    if(!terms.length){n.textContent=text;return}
    const re=new RegExp('('+terms.map(q=>q.replace(/[.*+?^${}()|[\]\\]/g,'\\$&')).join('|')+')','g');
    text.split(re).forEach((v,i)=>n.append(i%2?el('mark','',v):document.createTextNode(v)));
  }
  if(typeof a.transcript==='string'&&a.transcript)annotate('截图识别结果',a.transcript);
  if(r.text)annotate('对话原文',r.text);
  d.append(el('small','','AI 可能误读对话，结论仅供参考。'));
  switchTo('report');
}
update();
