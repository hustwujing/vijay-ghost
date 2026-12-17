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
  SERVICE:'无法访问屏幕共享。请在 Mac 的「系统设置 → 通用 → 共享」中检查屏幕共享是否已开启。',
  AUTH:'VNC 密码未通过，请核对 Mac 屏幕共享设置中的独立密码。',
  ACCOUNT:'Mac 账号认证失败，请检查用户名、登录密码和屏幕共享的用户权限。',
  SCHEME:'服务器未提供 Mac 账号或标准 VNC 密码认证。',
  PROTOCOL:'屏幕共享协议协商失败，请确认目标是兼容的 VNC 服务。',
  CLOSED:'共享已结束或网络已断开。可从手机重新连接。',
  CLIENT:'查看器未能运行，请检查系统 WebView 版本。',
  DATA:'收到的画面数据无法解码。',
  QUEUE:'当前网络传输过慢，请重新连接。',
  TIMEOUT:'等待响应超时，请检查网络和 Mac 共享状态。'
};
let appleLogin=false;
let echo='', composing=false;
function resetEcho(mask=true){
  echo='';
  composing=false;
  $('input').value='';
  if(mask){
    $('input').type='password';
    $('reveal').textContent='显示';
    $('reveal').setAttribute('aria-pressed','false');
  }
}
document.addEventListener('visibilitychange',()=>{if(document.hidden)resetEcho()});
window.addEventListener('pagehide',()=>resetEcho());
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
  $('secret').value='';
  resetEcho();
  $('login').hidden=$('tools').hidden=true;
  $('panel').hidden=false;
  document.querySelector('header').hidden=false;
  $('close').textContent='返回';
  $('title').textContent=live?'连接已结束':'连接未完成';
  if(index<steps.length)steps[index].className='bad';
  if(appleLogin && code==='AUTH')code='ACCOUNT';
  if(rfb)rfb._rfbCredentials={};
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
    // RFB 3.7+ offers a list. Pick Apple Remote Desktop when present,
    // even when the server advertises classic VNC first. Never retry credentials.
    class Viewer extends RFB {
      _negotiateSecurity(){
        if(this._rfbVersion>=3.7){
          if(this._sock.rQwait('count',1))return false;
          const count=this._sock.rQpeek8();
          if(this._sock.rQwait('types',count+1))return false;
          this.preferred=this._sock.rQpeekBytes(count+1).subarray(1).includes(30)?30:2;
        }
        return super._negotiateSecurity();
      }
      _isSupportedSecurityType(type){return type===this.preferred}
      _negotiateAuthentication(){
        // RFB 3.3 allows the server to pick the scheme.
        if(![2,30].includes(this._rfbAuthScheme)){stop('SCHEME');return false}
        return super._negotiateAuthentication();
      }
      async _negotiateARDAuthAsync(...args){
        try{await super._negotiateARDAuthAsync(...args)}
        catch(e){stop('PROTOCOL')}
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
    rfb.addEventListener('credentialsrequired',event=>{
      appleLogin=event.detail.types.includes('username');
      $('account').hidden=!appleLogin;
      $('username').required=appleLogin;
      $('title').textContent=appleLogin?'登录 Mac':'验证 VNC 密码';
      $('secretLabel').textContent=appleLogin?'Mac 登录密码':'独立 VNC 密码';
      $('secret').placeholder=appleLogin?'输入此 Mac 的登录密码':'输入屏幕共享设置中的密码';
      stage(3,appleLogin?'使用获准共享屏幕的 Mac 本机账号。密码仅用于本次连接。':
          '这台机器只提供 VNC 密码验证。请勿使用 Mac 登录密码或 Relay 密码。');
      $('login').hidden=false;
      port.postMessage('credentials');
      $(appleLogin&&!$('username').value?'username':'secret').focus();
    });
    $('login').onsubmit=e=>{
      e.preventDefault();
      const password=$('secret').value;
      const username=$('username').value.trim();
      if(appleLogin){
        const length=value=>new TextEncoder().encode(value).length;
        if(!username || !password || length(username)>63 || length(password)>63){
          $('note').textContent='Mac 用户名和密码不能为空，每项最多 63 个 UTF-8 字节。';
          return;
        }
      }else if(!/^[\x20-\x7e]{1,8}$/.test(password)){
        $('note').textContent='独立 VNC 密码限 1 至 8 个可打印 ASCII 字符。';
        return;
      }
      $('secret').value='';
      $('login').hidden=true;
      $('note').textContent='正在验证…';
      port.postMessage('auth');
      rfb.sendCredentials(appleLogin?{username,password}:{password});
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
      if(data.startsWith('user:') && !$('username').value)$('username').value=data.slice(5);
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
    // Retain only the current typing segment. Send edits once, after IME commit.
    const commit=()=>{
      if(!live || ended || readOnly || composing)return;
      const before=Array.from(echo), after=Array.from(input.value);
      let prefix=0;
      while(prefix<before.length && before[prefix]===after[prefix])prefix++;
      let suffix=0;
      while(suffix<before.length-prefix && suffix<after.length-prefix &&
            before[before.length-1-suffix]===after[after.length-1-suffix])suffix++;
      if(prefix===before.length && prefix===after.length)return;
      // Remote caret rests at the end, even after an edit in the middle.
      for(let i=0;i<suffix;i++)rfb.sendKey(0xff51,null);
      for(let i=prefix;i<before.length-suffix;i++)rfb.sendKey(0xff08,null);
      for(const c of after.slice(prefix,after.length-suffix))rfb.sendKey(keysyms.lookup(c.codePointAt(0)),null);
      for(let i=0;i<suffix;i++)rfb.sendKey(0xff53,null);
      echo=after.slice(-128).join('');
      if(input.value!==echo)input.value=echo;
    };
    const special=key=>{
      if(!live || ended || readOnly || composing)return;
      if(key===0xff08){
        echo=Array.from(echo).slice(0,-1).join('');
        input.value=echo;
      }else resetEcho();
      rfb.sendKey(key,null);
    };
    input.oncompositionstart=()=>{composing=true};
    input.oncompositionend=()=>{composing=false;commit()};
    input.oninput=e=>{if(!e.isComposing)commit()};
    input.onbeforeinput=e=>{
      if(composing||e.isComposing)return;
      if(e.inputType==='deleteContentBackward' && !input.value){
        e.preventDefault();special(0xff08);
      }else if(e.inputType==='insertLineBreak'){
        e.preventDefault();special(0xff0d);
      }
    };
    input.onkeydown=e=>{
      if(composing || e.isComposing)return;
      if(e.key==='Enter'||(e.key==='Backspace'&&!input.value)){
        e.preventDefault();
        special(e.key==='Enter'?0xff0d:0xff08);
      }
    };
    $('reveal').onclick=()=>{
      const visible=input.type==='password';
      input.type=visible?'text':'password';
      $('reveal').textContent=visible?'隐藏':'显示';
      $('reveal').setAttribute('aria-pressed',String(visible));
      input.focus();
    };
    $('screen').addEventListener('pointerdown',()=>resetEcho(),true);
    $('keyboard').onclick=()=>{
      $('typing').hidden=!$('typing').hidden;
      if($('typing').hidden)resetEcho();
      else input.focus();
    };
    document.querySelectorAll('[data-key]').forEach(b=>b.onclick=()=>{
      special(Number(b.dataset.key));
      if(!$('typing').hidden)input.focus();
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
