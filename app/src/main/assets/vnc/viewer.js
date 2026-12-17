'use strict';
const $ = id => document.getElementById(id);
const steps = Array.from($('steps').children);
const errors = {
  SETUP:'请先完成手机端账号和运行环境设置。',
  RELAY:'Relay 尚未连接，请回首页检查通道。',
  SSH:'无法登录 Mac。请先从「终端」登录一次，确认已启用远程登录并授权手机公钥。',
  KEY:'Mac 没有接受手机公钥，请先到终端完成 SSH 登录授权。',
  HOST:'主机身份未验证或已经变化，请先在终端核实这台 Mac。',
  POLICY:'SSH 服务不允许本次转发，请联系管理员确认访问策略。',
  SERVICE:'无法访问屏幕共享。请在 Mac 的「系统设置 → 通用 → 共享」中检查屏幕共享及 VNC 密码。',
  AUTH:'VNC 密码未通过，请核对 Mac 屏幕共享设置中的独立密码。',
  SCHEME:'服务器未提供标准 VNC 密码验证。请在 Mac 屏幕共享详情中检查 VNC 访问选项。',
  PROTOCOL:'屏幕共享协议协商失败，请确认目标是兼容的 VNC 服务。',
  CLOSED:'共享已结束或网络已断开。可从手机重新连接。',
  CLIENT:'查看器未能运行，请检查系统 WebView 版本。',
  DATA:'收到的画面数据无法解码。',
  QUEUE:'当前网络传输过慢，请重新连接。',
  TIMEOUT:'等待响应超时，请检查网络和 Mac 共享状态。'
};
let port, rfb, ended=false, index=0, live=false, readOnly=true, firstRect=false;
function stage(n,hint) {
  index=n;
  steps.forEach((li,i)=>li.className=i<n?'pass':i===n?'active':'');
  $('note').textContent=hint;
}
stage(0,'正在检查 Relay 通道…');
function stop(code) {
  if(ended)return;
  ended=true;
  $('secret').value=$('input').value='';
  $('login').hidden=$('tools').hidden=true;
  $('panel').hidden=false;
  document.querySelector('header').hidden=false;
  $('close').textContent='返回';
  $('title').textContent=live?'连接已结束':'连接未完成';
  if(index<steps.length)steps[index].className='bad';
  $('note').textContent=errors[code] || errors.PROTOCOL;
  $('failure').hidden=false;
  $('code').textContent='VNC-'+Math.min(index+1,5)+'-'+code;
  port?.postMessage('stop');
  if(rfb && !['disconnecting','disconnected'].includes(rfb._rfbConnectionState))rfb.disconnect();
}
$('copy').onclick=()=>{
  const code=$('code').textContent;
  port?.postMessage('copy:'+code);
};
$('retry').onclick=()=>port?.postMessage('retry');
$('exit').onclick=$('close').onclick=()=>port?.postMessage('exit');
window.addEventListener('message',async event=>{
  if(port || !event.ports[0] || !['view','control'].includes(event.data))return;
  port=event.ports[0];
  readOnly=event.data==='view';
  $('mode').textContent=readOnly?'VNC · 仅查看':'VNC · 控制';
  if(readOnly)document.querySelectorAll('[data-key],#keyboard').forEach(b=>b.hidden=true);
  try {
    const {default:RFB}=await import('./novnc/core/rfb.js');
    const {default:keysyms}=await import('./novnc/core/input/keysymdef.js');
    // Restrict negotiation to password authentication, including RFB 3.3
    // where the server selects the method. Never accept None or request OS credentials.
    class Viewer extends RFB {
      _isSupportedSecurityType(type){return type===2}
      _negotiateAuthentication(){
        if(this._rfbAuthScheme!==2){stop('SCHEME');return false}
        return super._negotiateAuthentication();
      }
      _handleDataRect(){
        const complete=super._handleDataRect();
        if(complete && !firstRect && this._FBU.width && this._FBU.height){
          firstRect=true;
          requestAnimationFrame(()=>{if(!ended)showDesktop()});
        }
        return complete;
      }
    }
    const socket={
      binaryType:'arraybuffer', protocol:'', readyState:'open',
      onopen:null,onclose:null,onerror:null,onmessage:null,
      send(bytes){
        if(ended)return;
        let str='';
        for(let i=0;i<bytes.length;i+=8192)str+=String.fromCharCode(...bytes.subarray(i,i+8192));
        port.postMessage('b:'+btoa(str));
      },
      close(){
        this.readyState='closed';
        queueMicrotask(()=>{if(rfb?._rfbConnectionState==='disconnecting')this.onclose?.({code:1000})});
      }
    };
    rfb=new Viewer($('screen'),socket,{shared:true});
    rfb.scaleViewport=true;
    rfb.viewOnly=readOnly;
    rfb.qualityLevel=5;
    rfb.compressionLevel=6;
    rfb.addEventListener('credentialsrequired',()=>{
      stage(3,'请输入屏幕共享中的 VNC 密码，不要使用 Mac 登录密码或 Relay 密码。');
      $('title').textContent='验证屏幕共享';
      $('login').hidden=false;
      port.postMessage('credentials');
      $('secret').focus();
    });
    $('login').onsubmit=e=>{
      e.preventDefault();
      const password=$('secret').value;
      if(!/^[\x20-\x7e]{1,8}$/.test(password)){
        $('note').textContent='标准 VNC 密码只使用前 8 个字节。请输入 1 至 8 个可打印 ASCII 字符。';
        return;
      }
      $('secret').value='';
      $('login').hidden=true;
      $('note').textContent='正在验证…';
      port.postMessage('auth');
      rfb.sendCredentials({password});
    };
    rfb.addEventListener('securityfailure',()=>stop('AUTH'));
    rfb.addEventListener('connect',()=>{
      rfb._rfbCredentials={};
      stage(4,'密码已通过，等待首帧…');
    });
    rfb.addEventListener('disconnect',()=>stop(index===2?'SCHEME':index===3?'AUTH':live?'CLOSED':'PROTOCOL'));
    port.onmessage=({data})=>{
      if(data==='copied'){$('copy').textContent='已复制';return}
      if(ended)return;
      if(data==='relay')stage(1,'正在通过 SSH 访问这台 Mac 的屏幕共享…');
      if(data==='server')stage(2,'已收到 Mac 的响应，正在协商 VNC 协议…');
      if(data.startsWith('error:'))stop(data.slice(6));
      if(data.startsWith('b:')){
        try{
          const str=atob(data.slice(2));
          const bytes=new Uint8Array(str.length);
          for(let i=0;i<str.length;i++)bytes[i]=str.charCodeAt(i);
          socket.onmessage({data:bytes.buffer});
        }catch(e){stop('DATA')}
        finally{port.postMessage('ack')}
      }
    };
    const input=$('input');
    const sendText=()=>{
      if(!live||readOnly)return;
      const value=input.value;
      input.value='';
      for(const c of value) rfb.sendKey(keysyms.lookup(c.codePointAt(0)),null);
    };
    input.oninput=e=>{if(!e.isComposing)sendText()};
    input.oncompositionend=()=>setTimeout(sendText,0);
    input.onkeydown=e=>{
      if(!e.isComposing && ['Enter','Backspace'].includes(e.key)){
        e.preventDefault();
        rfb.sendKey(e.key==='Enter'?0xff0d:0xff08,null);
      }
    };
    $('keyboard').onclick=()=>{
      $('typing').hidden=!$('typing').hidden;
      if(!$('typing').hidden)input.focus();
    };
    document.querySelectorAll('[data-key]').forEach(b=>b.onclick=()=>{
      if(live&&!readOnly)rfb.sendKey(Number(b.dataset.key),null);
    });
    $('fit').onclick=()=>{
      rfb.scaleViewport=!rfb.scaleViewport;
      rfb.clipViewport=!rfb.scaleViewport;
      rfb.dragViewport=!rfb.scaleViewport;
      $('fit').textContent=rfb.scaleViewport?'原始大小':'适应屏幕';
      $('drag').hidden=rfb.scaleViewport;
      $('drag').classList.toggle('selected',rfb.dragViewport);
    };
    $('drag').onclick=()=>{
      rfb.dragViewport=!rfb.dragViewport;
      $('drag').classList.toggle('selected',rfb.dragViewport);
    };
    $('full').onclick=()=>{
      const header=document.querySelector('header');
      header.hidden=!header.hidden;
      $('full').textContent=header.hidden?'还原':'全屏';
    };
    port.postMessage('start');
  }catch(e){stop('CLIENT')}
},{once:true});
function showDesktop(){
  live=true;
  port.postMessage('live');
  stage(5,'已连接');
  $('title').textContent='连接成功';
  setTimeout(()=>{
    if(ended)return;
    $('panel').hidden=true;
    $('tools').hidden=false;
    $('close').textContent='断开';
  },350);
}
