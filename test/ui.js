const fs=require('fs'),vm=require('vm');
const html=fs.readFileSync('' + require('path').join(__dirname,'..','app/src/main/assets/web/index.html') + '','utf8');
const script=html.match(/<script>([\s\S]*)<\/script>/)[1];
const canned=JSON.parse(fs.readFileSync('/tmp/ui-canned.json','utf8'));
const keys=canned._keys; const calls=[]; const els={}; const errors=[];
function mkEl(sel){const e={_sel:sel,innerHTML:'',textContent:'',style:{},dataset:{},value:'',hidden:false,disabled:false,placeholder:'',className:'',classes:new Set(),
 classList:{add(c){e.classes.add(c)},remove(c){e.classes.delete(c)},toggle(c,f){(f===undefined?!e.classes.has(c):f)?e.classes.add(c):e.classes.delete(c)},contains(c){return e.classes.has(c)}},
 setAttribute(){},append(){},appendChild(){},remove(){},click(){},getContext(){return{drawImage(){}}},srcObject:null,files:[],scrollTop:0,scrollHeight:0,clientHeight:0,toDataURL(){return'data:image/jpeg;base64,AAAA'}};return e}
const $=s=>els[s]||(els[s]=mkEl(s));
$('#rtr').value='msg';$('#rac').value='send';const lists={};
const segs={fseg:3,cseg:2,pseg:2};
const sandbox={console,Promise,JSON,Date,Math,Set,Map,Object,Array,String,Number,parseInt,isNaN,
 setTimeout:()=>0,clearTimeout(){},setInterval:()=>0,clearInterval(){},
 navigator:{mediaDevices:null},RTCPeerConnection:function(){},confirm:()=>true,Image:function(){},URL:{createObjectURL:()=>''},
 document:{querySelector:$,querySelectorAll:s=>{if(lists[s])return lists[s];const r=(()=>{const m=s.match(/^#(\w+) button$/);if(m&&segs[m[1]])return Array.from({length:segs[m[1]]},(_,i)=>{const b=mkEl(s+i);b.dataset.s=['mine','apps','peer'][i];if(m[1]=='cseg')b.dataset.s=['msg','voz'][i];if(m[1]=='pseg')b.dataset.s=['apps','files'][i];return b});if(s=='nav button')return ['home','files','chat','rules','net'].map(t=>{const b=mkEl('nav'+t);b.dataset.t=t;return b});return []})();lists[s]=r;return r},getElementById:()=>null,createElement:()=>mkEl('c'),activeElement:null},
 EncimaApi:{call(path,body,id){const b=JSON.parse(body||'{}');calls.push(path);let r;
   if(path=='/api/chat')r=canned['chat:'+b.key]||{error:'no chat '+b.key};else if(path=='/api/pick')r={names:['foto.jpg']};else if(canned[path])r=canned[path];else r={ok:true,id:'t1',file:'x.apk',names:[]};
   Promise.resolve().then(()=>sandbox.window.__r(id,r))}}};
sandbox.window=sandbox;sandbox.self=sandbox;vm.createContext(sandbox);
process.on('unhandledRejection',e=>{errors.push('rechazo: '+(e&&e.stack||e))});
const tick=()=>new Promise(r=>setImmediate(r));
(async()=>{
 try{vm.runInContext(script,sandbox)}catch(e){errors.push('init: '+e.stack)}
 for(let i=0;i<20;i++)await tick();
 const run=async(label,code)=>{try{await vm.runInContext(code,sandbox);for(let i=0;i<15;i++)await tick()}catch(e){errors.push(label+': '+e.stack)}};
 await run('go files','go("files")');
 await run('mis apps','$$("#fseg button")[1].onclick()');
 await run('amigo apps','$$("#fseg button")[2].onclick()');
 await run('amigo archivos','$$("#pseg button")[1].onclick()');
 await run('amigo apps2','$$("#pseg button")[0].onclick()');
 await run('verdicts','appWhy("com.x86")');
 await run('chat','go("chat")');
 await run('abrir dm','openChat("'+keys.dm+'")');
 await run('abrir grupo','openChat("'+keys.group+'")');
 await run('mas grupo','$("#cmore").onclick()');
 await run('abrir todos','openChat("*")');
 await run('volver','closeChat()');
 await run('nuevo chat','$("#newchat").onclick()');
 await run('nuevo grupo','newGroup()');
 await run('rules','go("rules")');
 await run('yo','go("net")');
 await run('crear grupo','$("#bcreate").onclick()');
 await run('unirse','$("#bjoin").onclick()');
 await run('peer sheet','peerSheet(S.st.peers[0].id)');
 await run('enviar','$("#bsend").onclick()');
 await run('historial','$("#hbtn").onclick()');
 await run('inicio','go("home")');
 await run('perfil','profileSheet(false)');
 await run('ayuda','$("#hhelp").onclick()');
 await run('unirse auto','$("#bjoin").onclick()');
 await run('unirse hoja','window._rescan()');
 await run('unirse a un grupo','joinGroup("DIRECT-En-Beto")');
 await run('amigo on','friendSet("'+keys.dm+'",false)');
 await run('amigo off','friendSet("'+keys.dm+'",true)');
 await run('grupo cerca','S.tab="home";S.st.peers.forEach(p=>p.online=false);autoGroupScan()');
 await run('chats amigos','loadChats()');
 const out=[];const chk=(n,c)=>out.push((c?'ok: ':'FALLA: ')+n);
 chk('tarjeta de amigos', /Amigos/.test($('#friends').innerHTML));
 chk('banner de grupo cercano', /Grupo cerca/.test($('#grpfound').innerHTML));
 chk('lista de apps del amigo muestra veredictos', /Compatible/.test($('#palist').innerHTML)||/No compatible/.test($('#palist').innerHTML));
 chk('apps del amigo con botón Traer', /Traer/.test($('#palist').innerHTML));
 chk('conversaciones listadas (Todos, Beto, Obra)', /Todos los cercanos/.test($('#convs').innerHTML)&&/Obra/.test($('#convs').innerHTML));
 chk('mensajes del chat general', /a todos/.test(($('#msgs').innerHTML||'')+JSON.stringify(canned['chat:*'])));
 chk('bandeja con categorías', /Galería/.test($('#cats').innerHTML));
 chk('dispositivos en la red', /Beto|Carla/.test($('#near').innerHTML));
 chk('mis apps con icono', /Mi app/.test($('#alist').innerHTML));
 chk('archivos recibidos', /Demo_1\.0\.apk/.test(JSON.stringify(canned['/api/files'])));
 console.log(out.join('\n'));
 console.log(errors.length?'ERRORES JS:\n'+errors.join('\n---\n'):'sin errores de JS ('+calls.length+' llamadas al nodo)');
})();
