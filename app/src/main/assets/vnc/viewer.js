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
  AUTH:'独立屏幕共享密码未通过，请核对 Mac 屏幕共享设置中的独立密码。',
  ACCOUNT:'Mac 账号认证失败，请检查用户名、登录密码和屏幕共享的用户权限。',
  CANCELLED:'已取消密码输入或手机认证。',
  INSECURE:'请先设置安全锁屏，再使用保存的密码。',
  EXPIRED:'手机认证已超时，请重新连接并验证身份。',
  LOCKED:'手机认证暂时锁定，请稍后重试。',
  UNAVAILABLE:'手机认证或密钥库暂不可用，请稍后重试。',
  RECOVERY:'密码密钥或密文不可用，需要恢复。原记录已保留。',
  STORAGE:'密码记录无法读取或更新，请检查存储空间并重启应用。',
  SCHEME:'服务器未提供 Mac 账号或独立屏幕共享密码认证。',
  PROTOCOL:'屏幕共享协议协商失败，请确认目标是兼容的屏幕共享服务。',
  CLOSED:'共享已结束或网络已断开。可从手机重新连接。',
  CLIENT:'查看器未能运行，请检查系统 WebView 版本。',
  DATA:'收到的画面数据无法解码。',
  QUEUE:'当前网络传输过慢，请重新连接。',
  TIMEOUT:'等待响应超时，请检查网络和 Mac 共享状态。'
};
let scheme, attempt, provided=false, submitted=false, acknowledged=false;
let prioritizing=false,queuedUpdate,updateTimer,priorityTimer,stopPush=false;
function releaseUpdate(){
  clearTimeout(updateTimer);
  const request=queuedUpdate;
  queuedUpdate=null;
  if(request&&!ended&&live)port.postMessage('protocol:'+inputEpoch+':'+request);
}
function prioritizeHandshake(active){
  clearTimeout(priorityTimer);
  prioritizing=active;
  if(active){
    // Leave gaps for the new SSH channel on the shared Relay connection.
    // Never defer authentication, key events, pointer releases or the first frame.
    priorityTimer=setTimeout(()=>prioritizeHandshake(false),13500);
    if(rfb?._enabledContinuousUpdates&&!stopPush)rfb.pausePush();
  }else{
    releaseUpdate();
    if(!ended&&live)rfb?.resumePush();
  }
}
function clearCredentials(){
  if(!rfb)return;
  const credentials=rfb._rfbCredentials;
  for(const key of Object.keys(credentials)){
    if(credentials[key] instanceof Uint8Array)credentials[key].fill(0);
    delete credentials[key];
  }
  rfb._rfbCredentials={};
}
let toolbar,meter,meterTimer,inputAt,updateDelay,updatedAt;
let receivedBytes=0,painted=0;
function startMeter(){
  meter=installConnectionMeter(true);
  let before=performance.now(),bytes=receivedBytes,frames=painted;
  function sample(){
    const now=performance.now(),dt=now-before;
    if(!paused&&!ended&&!document.hidden){
      window.DesktopPreferences?.received?.(receivedBytes);
      meter.update({size:rfb._fbWidth+'×'+rfb._fbHeight,
        fps:dt>=500?(painted-frames)*1000/dt:undefined,
        rate:dt>=500?(receivedBytes-bytes)*8/dt:undefined,traffic:receivedBytes,
        delay:now-updatedAt<5000?updateDelay:undefined});
    }
    before=now;bytes=receivedBytes;frames=painted;
  }
  meterTimer=setInterval(sample,1000);
}
let echo='', composing=false, paused=true, wantsInput=false, inputEpoch=0, pointerMask=0;
function resetEcho(mask=true){
  echo='';
  composing=false;
  $('input').value='';
  if(mask){
    $('input').type='password';
    $('reveal').textContent='普通输入';
    $('reveal').setAttribute('aria-pressed','false');
  }
}
document.addEventListener('visibilitychange',()=>{if(document.hidden)resetEcho()});
window.addEventListener('pagehide',()=>stop('CLOSED'));
let port, rfb, ended=false, index=0, live=false, readOnly=true;
function stage(n,hint) {
  index=n;
  steps.forEach((li,i)=>li.className=i<n?'pass':i===n?'active':'');
  $('note').textContent=hint;
}
stage(0,'正在检查 Relay 通道…');
function stop(code) {
  if(ended)return;
  clearTimeout(priorityTimer);clearTimeout(updateTimer);queuedUpdate=null;
  clearInterval(meterTimer);
  meter?.stop();
  window.desktopControls?.reset();
  ended=true;
  attempt=null;
  submitted=acknowledged=false;
  clearCredentials();
  resetEcho();
  toolbar?.stop();
  $('panel').hidden=false;
  document.querySelector('header').hidden=false;
  $('close').textContent='返回';
  $('title').textContent=live?'连接已结束':'连接未完成';
  if(index<steps.length)steps[index].className='bad';
  if(scheme==='ARD' && code==='AUTH')code='ACCOUNT';
  $('note').textContent=errors[code] || errors.PROTOCOL;
  $('failure').hidden=false;
  $('code').textContent='RD-'+Math.min(index+1,5)+'-'+code;
  port?.postMessage('stop');
  if(rfb && !['disconnecting','disconnected'].includes(rfb._rfbConnectionState))rfb.disconnect();
}
$('copy').onclick=()=>{
  const code=$('code').textContent;
  port?.postMessage('copy:VNC-'+code.slice(3));
};
$('details').onclick=()=>port?.postMessage('details');
$('retry').onclick=()=>port?.postMessage('retry');
$('exit').onclick=$('close').onclick=()=>port?.postMessage('exit');
window.addEventListener('message',async event=>{
  if(port || !event.ports[0] || !['view','control'].includes(event.data))return;
  port=event.ports[0];
  readOnly=event.data==='view';
  $('mode').textContent=readOnly?'仅查看':'控制桌面';
  if(readOnly)document.querySelectorAll('[data-key],#keyboard').forEach(b=>b.hidden=true);
  try {
    const {initLogging}=await import('./novnc/core/util/logging.js');
    initLogging('none'); // Protocol failure details can include arbitrary remote text.
    const {default:RFB}=await import('./novnc/core/rfb.js');
    const {default:GestureHandler}=await import('./novnc/core/input/gesturehandler.js');
    const {releaseCapture}=await import('./novnc/core/util/events.js');
    const {default:keysyms}=await import('./novnc/core/input/keysymdef.js');
    // 1.7 assumes every touchend belongs to this recognizer. An up/cancel
    // from the old input epoch must not mutate the new tap state.
    class SessionGestures extends GestureHandler {
      _touchEnd(id,x,y){
        if(this._ignored.includes(id) || this._tracked.some(t=>t.id===id))super._touchEnd(id,x,y);
      }
    }
    // RFB 3.7+ offers a list. Pick Apple Remote Desktop when present,
    // even when the server advertises classic VNC first. Never retry credentials.
    class Viewer extends RFB {
      pausePush(){
        stopPush=true;
        RFB.messages.enableContinuousUpdates(this._sock,false,0,0,this._fbWidth,this._fbHeight);
      }
      resumePush(){
        if(!stopPush&&!this._enabledContinuousUpdates&&this.pausedPush){
          this.pausedPush=false;
          this._enabledContinuousUpdates=true;
          this._updateContinuousUpdates();
        }
      }
      _normalMsg(){
        const result=super._normalMsg();
        if(stopPush&&!this._enabledContinuousUpdates&&!ended){
          // Wait for EndOfContinuousUpdates before requesting individual frames.
          stopPush=false;
          this.pausedPush=true;
          if(prioritizing)RFB.messages.fbUpdateRequest(this._sock,true,0,0,this._fbWidth,this._fbHeight);
          else this.resumePush();
        }
        return result;
      }
      constructor(...args){
        super(...args);
        // Observe this viewer's pinned Display at the decoder boundary. A
        // CopyRect can reuse trusted pixels but never creates initial content.
        // H.264 reset and context-only packets don't schedule videoFrame.
        const display=this._display;
        // Count actual damaged canvas flips, not SSH reads or empty updates.
        const flip=display.flip.bind(display);
        display.flip=queued=>{
          const b=display._damageBounds;
          const paint=(queued||!display.pending())&&b.right>b.left&&b.bottom>b.top;
          flip(queued);
          if(!paint||!live||paused||ended)return;
          painted++;
          if(inputAt!==undefined){
            updatedAt=performance.now();
            updateDelay=updatedAt-inputAt<5000?updatedAt-inputAt:undefined;
            inputAt=undefined;
          }
        };
        for(const name of ['fillRect','blitImage','imageRect','videoFrame']){
          const draw=display[name].bind(display);
          display[name]=(...params)=>{
            draw(...params);
            if(!this.decoding || this.frameReady)return;
            const [x,y,w,h]=params;
            if(w>0 && h>0 && x<this._fbWidth && y<this._fbHeight)this.updatePixels=true;
          };
        }
      }
      _updateScale(){
        if(window.desktopControls)desktopControls.layout();
        else super._updateScale();
      }
      _resize(width,height){
        // Invalidate even a flushed update awaiting its animation callback.
        this.pendingFrame=null;
        this.updatePixels=false;
        this.frameReady=false;
        if(!paused)this.pauseInput();
        super._resize(width,height);
      }
      resumeIfReady(){
        if(!this.frameReady || !wantsInput || !paused || ended)return;
        this._gestures.attach(this._canvas);
        this.viewOnly=readOnly;
        paused=false;
        toolbar?.restoreActions();
        meter?.resume();
      }
      pauseInput(){
        inputAt=updateDelay=undefined;
        meter?.pause();
        window.desktopControls?.reset();
        paused=true;
        toolbar?.pause();
        resetEcho();
        // noVNC 1.7 detach cancels the long-press and two-touch timers but
        // retains tracked touches. Never reuse that recognizer on resume.
        this._gestures.detach();
        this._gestures=new SessionGestures();
        clearTimeout(this._mouseMoveTimer);
        this._mouseMoveTimer=null;
        this._mouseLastMoveTime=0;
        this._keyboard.ungrab();
        if(pointerMask){
          const {x=0,y=0}=this._mousePos;
          this._sendMouse(x,y,0);
        }
        if(document.captureElement===this._canvas)releaseCapture();
        this._mouseButtonMask=pointerMask=0;
        this._mousePos={};
        this._viewportDragPos={};
        this._viewportDragging=this._viewportHasMoved=false;
        this._gestureLastTapTime=this._gestureFirstDoubleTapEv=null;
        this._gestureLastMagnitudeX=this._gestureLastMagnitudeY=0;
        this._accumulatedWheelDeltaX=this._accumulatedWheelDeltaY=0;
        this.viewOnly=true;
      }
      _handleMouse(event){
        if(!paused)super._handleMouse(event);
      }
      _handleGesture(event){
        if(!paused)super._handleGesture(event);
      }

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
        if(ended)return false;
        // noVNC 1.7 emits one response via socket.send immediately before
        // SecurityResult. The native SSH writer separately acknowledges it.
        if(this.ardPending){
          // A deferred sendCredentials resume can run after the last challenge
          // fragment has already started encryption. Only queued data is early.
          if(!this._sock.rQwait('premature ARD data',1))stop('PROTOCOL');
          return false;
        }
        const result=super._negotiateAuthentication();
        if(this._rfbInitState==='SecurityResult'){
          clearCredentials();
          // Even a single queued byte predates the response we just sent.
          if(!submitted || !this._sock.rQwait('premature security result',1)){
            stop('PROTOCOL');
            return false;
          }
        }
        return result;
      }
      _handleSecurityResult(){
        // securityfailure can also mean pre-auth negotiation failed. Only a
        // complete SecurityResult after we sent a response can update the vault.
        if(ended || this._sock.rQwait('security result',4))return false;
        if(!submitted || !acknowledged){stop('PROTOCOL');return false}
        submitted=acknowledged=false;
        const status=new DataView(this._sock.rQpeekBytes(4).buffer).getUint32(0);
        clearCredentials();
        if(status===0){
          port.postMessage('credential-accepted:'+attempt);
          stage(4,'密码已通过，等待首帧…');
          return super._handleSecurityResult();
        }
        if(status===1)port.postMessage('credential-rejected:'+attempt);
        stop(status===1?'AUTH':'PROTOCOL');
        return false;
      }
      async _negotiateARDAuthAsync(...args){
        this.ardPending=true;
        try{await super._negotiateARDAuthAsync(...args)}
        catch(e){stop('PROTOCOL')}
        finally{this.ardPending=false;if(ended)clearCredentials()}
      }
      _framebufferUpdate(){
        // An update may span many socket reads. Mark only draws scheduled
        // by the decoder, never asynchronous render-queue replays.
        if(this._FBU.rects===0)this.updatePixels=false;
        let complete;
        this.decoding=true;
        try{complete=super._framebufferUpdate()}
        finally{this.decoding=false}
        if(complete && this.updatePixels && !this.frameReady && !this.pendingFrame){
          const frame=this.pendingFrame={};
          const current=()=>!ended && rfb===this && this.pendingFrame===frame &&
            this._rfbConnectionState==='connected';
          // The pinned flip can still be queued behind JPEG/video decode.
          this._display.flush().then(()=>{
            if(!current())return;
            requestAnimationFrame(()=>{
              if(!current())return;
              this.pendingFrame=null;
              this.frameReady=true;
              if(!live)showDesktop();
              this.resumeIfReady();
            });
          });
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
        if(rfb?._rfbInitState==='Authentication' && provided){
          if(!attempt || submitted){stop('PROTOCOL');return}
          submitted=true;
          port.postMessage('auth-response:'+attempt+':'+btoa(str));
          return;
        }
        // Pinned RFB flushes one key/pointer message at a time. Ordinary
        // zero-mask moves are input. Only a held button can require release.
        let kind='protocol';
        if(rfb?._rfbConnectionState==='connected'){
          if(bytes[0]===4)kind=bytes[1]?'input':'release';
          if(bytes[0]===255)kind=bytes[3]?'input':'release';
          if(bytes[0]===5){
            const mask=bytes[1];
            kind=pointerMask&&!mask?'release':'input';
            pointerMask=mask;
          }
        }
        if(kind==='input' && (paused || !live || readOnly))return;
        if(live&&kind==='protocol'&&bytes[0]===3&&bytes.length===10){
          if(prioritizing&&bytes[1]===1){
            if(!queuedUpdate)updateTimer=setTimeout(releaseUpdate,220);
            queuedUpdate=btoa(str);
            return;
          }
          clearTimeout(updateTimer);queuedUpdate=null;
        }
        if(kind==='input' && (inputAt===undefined||performance.now()-inputAt>5000))
          inputAt=performance.now();
        port.postMessage(kind+':'+inputEpoch+':'+btoa(str));
      },
      close(){
        this.readyState='closed';
        queueMicrotask(()=>{if(rfb?._rfbConnectionState==='disconnecting')this.onclose?.({code:1000})});
      }
    };
    rfb=new Viewer($('screen'),socket,{shared:true});
    rfb.scaleViewport=true;
    rfb.viewOnly=true;
    rfb.qualityLevel=5;
    rfb.compressionLevel=6;
    rfb.addEventListener('credentialsrequired',()=>{
      if(ended || scheme)return;
      scheme=rfb._rfbAuthScheme===30?'ARD':'VNC';
      $('title').textContent=scheme==='ARD'?'登录 Mac':'验证独立屏幕共享密码';
      stage(3,'正在等待手机验证登录身份…');
      port.postMessage('credential-request:'+scheme);
    });
    rfb.addEventListener('securityfailure',()=>stop('PROTOCOL'));
    rfb.addEventListener('disconnect',()=>stop(index===2?'SCHEME':live?'CLOSED':'PROTOCOL'));
    port.onmessage=({data})=>{
      if(data==='copied'){$('copy').textContent='已复制';return}
      if(ended)return;
      if(data==='dispose'){stop('CLOSED');return}
      if(live&&(data==='handshake:on'||data==='handshake:off')){
        prioritizeHandshake(data==='handshake:on');return;
      }
      const action=/^(pause-input|clear-input|resume-input):([0-9]{1,15})$/.exec(data);
      if(action){
        const epoch=Number(action[2]);
        if(epoch<inputEpoch)return;
        if(action[1]==='resume-input'){
          if(!live || epoch===inputEpoch)return;
          inputEpoch=epoch;
          wantsInput=true;
          rfb.resumeIfReady();
        }else{
          inputEpoch=epoch;
          wantsInput=false;
          rfb.pauseInput();
          if(action[1]==='clear-input')
            port.postMessage('cleared:'+epoch+':'+JSON.stringify(desktopControls.snapshot()));
        }
        return;
      }
      if(data.startsWith('credential:')){
        const header='credential:'+scheme+':';
        attempt=data.slice(header.length,header.length+32);
        const prefix=header+attempt+':';
        if(!scheme || provided || rfb._rfbInitState!=='Authentication' ||
           !/^[0-9a-f]{32}$/.test(attempt) || !data.startsWith(prefix)){stop('PROTOCOL');return}
        const split=scheme==='ARD'?data.indexOf('\n',prefix.length):prefix.length-1;
        if((scheme==='ARD' && split<=prefix.length) || split+1>=data.length){stop('PROTOCOL');return}
        provided=true;
        $('note').textContent='正在验证…';
        try{
          const credentials={password:data.slice(split+1)};
          if(scheme==='ARD')credentials.username=data.slice(prefix.length,split);
          rfb.sendCredentials(credentials);
        }catch(e){stop('PROTOCOL')}
        finally{data=''}
        return;
      }
      if(data.startsWith('auth-sent:')){
        if(!submitted || acknowledged || data!=='auth-sent:'+attempt){stop('PROTOCOL');return}
        acknowledged=true;
        return;
      }
      if(data==='relay')stage(1,'正在通过 SSH 访问这台 Mac 的屏幕共享…');
      if(data==='server')stage(2,'已收到 Mac 的响应，正在协商屏幕共享…');
      if(data.startsWith('error:'))stop(data.slice(6));
      if(data.startsWith('b:')){
        try{
          // Reject even one early byte. A native batch read before the SSH flush
          // stays untagged even if its WebMessage arrives after the acknowledgment.
          const separator=data.indexOf(':',2);
          if((submitted && (!acknowledged || separator<0)) ||
             (separator>=0 && data.slice(2,separator)!==attempt)){
            stop('PROTOCOL');return;
          }
          const str=atob(data.slice(separator<0?2:separator+1));
          receivedBytes+=str.length;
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
      if(!live || ended || readOnly || paused || composing)return;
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
      if(!live || ended || readOnly || paused || composing)return;
      // VNC has no remote focus notifications. A nonempty secure submission
      // ends this input session even when the connection remains on VNC.
      const submitted=key===0xff0d && input.type==='password' && !!input.value;
      if(key===0xff08){
        echo=Array.from(echo).slice(0,-1).join('');
        input.value=echo;
      }else resetEcho();
      rfb.sendKey(key,null);
      if(submitted)toolbar.hideKeys();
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
        if(e.key==='Enter' && e.repeat)return;
        special(e.key==='Enter'?0xff0d:0xff08);
      }
    };
    $('reveal').onclick=()=>{
      const visible=input.type==='password';
      input.type=visible?'text':'password';
      $('reveal').textContent=visible?'安全输入':'普通输入';
      $('reveal').setAttribute('aria-pressed',String(visible));
      input.focus();
    };
    $('screen').addEventListener('pointerdown',()=>resetEcho(),true);
    document.querySelectorAll('[data-key]').forEach(b=>b.onclick=()=>{
      special(Number(b.dataset.key));
      if(!$('typing').hidden)input.focus();
    });
    rfb._screen.style.overflow='hidden';
    Object.assign(rfb._canvas.style,{position:'absolute',margin:'0'});
    const residual={x:0,y:0};
    const controls=installDesktopControls({
      source:rfb._canvas,
      onReset(){residual.x=residual.y=0},
      root:$('screen'),control:!readOnly,enabled:()=>live&&!paused&&!ended,
      size:()=>[rfb._fbWidth,rfb._fbHeight],
      render(left,top,scale,geometry){
        rfb._display.scale=scale;
        Object.assign(rfb._canvas.style,{left:left+'px',top:top+'px'});
        $('fit').textContent=geometry==='fit'?'原始大小':'适应屏幕';
        $('drag').hidden=geometry==='fit';
      },
      send({kind,x,y}){
        clearTimeout(rfb._mouseMoveTimer);
        rfb._mouseMoveTimer=null;
        const scale=rfb._display.scale;
        const cursor=kind==='scroll'?controls.pointer:{x,y};
        rfb._mousePos={
          x:Math.min(rfb._fbWidth-1,cursor.x*rfb._fbWidth)*scale,
          y:Math.min(rfb._fbHeight-1,cursor.y*rfb._fbHeight)*scale
        };
        const button=mask=>rfb._sendMouse(rfb._mousePos.x,rfb._mousePos.y,mask);
        const press=mask=>{button(mask);button(0)};
        if(kind==='scroll'){
          // One VNC wheel notch per 40 signed pixels. Keep sub-notch
          // motion across events and bound bursts from a stalled renderer.
          for(const [axis,delta,positive,negative] of [['x',x,32,64],['y',y,8,16]]){
            residual[axis]+=delta;
            const steps=Math.trunc(residual[axis]/40);
            residual[axis]%=40;
            for(let i=0;i<Math.min(8,Math.abs(steps));i++)press(steps>0?positive:negative);
          }
        }else if(kind==='right')press(4);
        else if(kind==='click'||kind==='double'){
          press(1);
          if(kind==='double')press(1);
        }else button(kind==='down'||kind==='drag'?1:0);
      }
    });
    window.addEventListener('desktopchange',()=>{
      if(live&&!ended&&!paused)rfb.qualityLevel=controls.zoomed?9:5;
    });
    $('fit').onclick=()=>{
      if(controls.mode==='pan')controls.setMode('trackpad');
      controls.setGeometry(controls.geometry==='fit'?'original':'fit');
    };
    $('drag').onclick=()=>controls.setMode(controls.mode==='pan'?'trackpad':'pan');
    window.addEventListener('desktopchange',()=>$('drag').classList.toggle('selected',controls.mode==='pan'));
    const symbols={Cmd:0xffeb,Option:0xffe9,Ctrl:0xffe3,Shift:0xffe1,
      Backspace:0xff08,Enter:0xff0d,Escape:0xff1b,Tab:0xff09,Space:32,
      Home:0xff50,Left:0xff51,Up:0xff52,Right:0xff53,Down:0xff54,
      PageUp:0xff55,PageDown:0xff56,End:0xff57,Delete:0xffff};
    toolbar=installDesktopToolbar({
      controls,control:!readOnly,enabled:()=>live&&!paused&&!ended,
      editor:$('typing'),exit:$('exit'),pan:$('drag'),clear:resetEcho,
      shortcut(flags,key){
        if(composing)return;
        if(!flags.length&&key==='Backspace')return special(symbols.Backspace);
        resetEcho(false);
        const held=[];
        try{
          for(const flag of flags){
            rfb.sendKey(symbols[flag],null,true);
            held.push(symbols[flag]);
          }
          rfb.sendKey(symbols[key]??key.toLowerCase().charCodeAt(0),null);
        }finally{
          for(const code of held.reverse())rfb.sendKey(code,null,false);
        }
      }
    });
    port.postMessage('start');
  }catch(e){stop('CLIENT')}
},{once:true});
function showDesktop(){
  stage(5,'已连接');
  $('title').textContent='连接成功';
  $('panel').hidden=true;
  toolbar.live();
  $('close').textContent='断开';
  live=true;
  startMeter();
  port.postMessage('live');
}
