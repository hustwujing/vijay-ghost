'use strict';
// Coordinates stay normalized across frame-size and viewport changes. The
// adapter sizes the actual surface so physical mouse hit-testing stays native.
window.installDesktopControls=function({root,source,size,render,enabled,control,send,onReset}){
  const clamp=(v,min,max)=>Math.max(min,Math.min(max,v));
  const cursor=document.createElement('div');
  cursor.style.cssText='position:absolute;z-index:1;pointer-events:none;border-radius:50%;width:18px;height:18px;border:2px solid white;background:#38cba7aa;box-shadow:0 0 0 1px black;transform:translate(-50%,-50%)';
  cursor.hidden=true;
  root.append(cursor);
  root.style.touchAction='none';
  let x=.5,y=.5,cx=.5,cy=.5,mode='trackpad',geometry='fit',sensitivity=1;
  let pad,hint,hintTimer,showing=false;
  if(control){
    const style=document.createElement('style');
    style.textContent=`
      #desktopStage{display:flex;flex:1 1 0;min-height:0;min-width:0;flex-direction:column;overflow:hidden}
      #desktopStage>main{min-width:0;min-height:0;flex:1 1 0}
      #trackpad{position:relative;flex:0 0 46%;max-height:480px;margin:0 10px max(10px,env(safe-area-inset-bottom));
        background:radial-gradient(#bacde515 1px,transparent 1.3px) center/16px 16px,
          linear-gradient(145deg,#1e2e43,#142032);border:1px solid #425673;border-radius:22px;
        box-shadow:inset 0 1px #ffffff12;touch-action:none;user-select:none;-webkit-user-select:none;
        -webkit-tap-highlight-color:transparent;display:grid;place-items:center;overflow:hidden}
      #trackpad[hidden],#trackpadHint[hidden]{display:none!important}
      #trackpad.active{border-color:#72d9bf}
      #trackpad>div{display:grid;justify-items:center;gap:8px;pointer-events:none;text-align:center;padding:8px;
        font:13px/1.5 system-ui;color:#a7bbd3}
      #trackpad b{color:#dfebfa;font-size:15px;font-weight:500;letter-spacing:1px}
      #trackpad svg{color:#81dfc4}
      #trackpadHint{position:absolute;z-index:3;left:50%;bottom:12%;transform:translateX(-50%);
        color:#f3f7ff;background:#1e2c40f5;box-shadow:0 2px 12px #0005;border:1px solid #43566e;
        font:14px/1.5 system-ui;padding:8px 16px;border-radius:24px;pointer-events:none;white-space:nowrap}
      @media(orientation:landscape){
        #desktopStage{flex-direction:row}
        #trackpad{flex-basis:28%;max-height:none;max-width:360px;margin:8px max(8px,env(safe-area-inset-right)) 8px 0}
      }
      @media(max-height:320px){#trackpad>div{gap:2px}#trackpad .padHelp{display:none}}
      @media(max-height:175px){#trackpad svg{display:none}}
    `;
    document.head.append(style);
    const stage=document.createElement('div');
    stage.id='desktopStage';
    root.before(stage);
    pad=document.createElement('section');
    pad.id='trackpad';pad.hidden=true;
    pad.setAttribute('aria-label','触摸板，单指移动，轻点点击，双指滚动');
    pad.innerHTML='<div><svg width="34" height="28" viewBox="0 0 34 28" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round"><rect x="2" y="2" width="30" height="24" rx="5"/><path d="M3 19h28M17 20v5M14 13V8m6 5V8"/></svg><b>触摸板</b><div class="padHelp">单指移动 · 轻点左键<br>双指滚动 · 双指轻点右键</div></div>';
    stage.append(root,pad);
    hint=document.createElement('div');
    hint.id='trackpadHint';hint.hidden=true;
    hint.setAttribute('role','status');hint.textContent='请使用触摸板';
    root.append(hint);
    pad.addEventListener('contextmenu',e=>e.preventDefault());
  }
  function syncPad(){
    if(!pad)return;
    pad.hidden=!showing||mode!=='trackpad';
    hint.hidden=true;
  }
  // Some Android WebViews omit individual pointer transitions from TouchEvents.
  // Reuse the gesture recognizer with complete MotionEvent snapshots on the pad.
  const nativePad=pad&&typeof window.DesktopPreferences?.trackpadBounds==='function';
  let nativeActive=false;
  if(nativePad){
    const bounds=()=>{
      const r=pad.getBoundingClientRect(),d=devicePixelRatio;
      window.DesktopPreferences.trackpadBounds(r.left*d,r.top*d,r.right*d,r.bottom*d);
    };
    new ResizeObserver(bounds).observe(pad);
    window.addEventListener('resize',bounds);
    window.addEventListener('desktopviewport',bounds);
    window.desktopPadInput=(action,index,points)=>{
      if(action===0){
        nativeActive=false;
        if(surface===pad&&fingers.size)reset();
      }
      if(action===3||!enabled()||pad.hidden||document.hidden){
        if(nativeActive)reset();
        nativeActive=false;
        return;
      }
      const all=points.map(([identifier,x,y])=>({identifier,clientX:x/devicePixelRatio,clientY:y/devicePixelRatio}));
      const point=all[index];
      if(!point)return;
      const start=action===0||action===5,end=action===1||action===6;
      if(start){
        const hit=document.elementFromPoint(point.clientX,point.clientY);
        if(!pad.contains(hit)){
          if(nativeActive)reset();
          nativeActive=false;
          return;
        }
        if(action===0)nativeActive=true;
      }
      if(!nativeActive)return;
      touch({nativePad:true,currentTarget:pad,target:pad,
        type:start?'touchstart':end?'touchend':'touchmove',
        touches:end?all.filter(t=>t!==point):all,changedTouches:start||end?[point]:all,
        preventDefault(){},stopImmediatePropagation(){}});
      if(action===1)nativeActive=false;
    };
  }
  let w,h,W,H,left,top,scale,minimum,zoom=1;
  // Local-only overview. Only the full decoded source is drawn, never the cropped viewport.
  const nav=document.createElement('div'),preview=document.createElement('canvas'),box=document.createElement('div');
  nav.id='viewportMap';nav.hidden=true;
  nav.setAttribute('aria-label','视口导航，点按跳转或拖动方框');
  nav.style.cssText='position:absolute;right:9px;top:42px;z-index:3;background:#182738;touch-action:none;'+
    'user-select:none;border-radius:3px;overflow:hidden;outline:1px solid #ffffff88;box-shadow:0 3px 12px #0007;transition:opacity .22s';
  preview.style.cssText='width:100%;height:100%;display:block;pointer-events:none';
  box.id='viewportBox';
  box.style.cssText='position:absolute;box-sizing:border-box;pointer-events:none;outline:2px solid #78f6d4;'+
    'outline-offset:-2px;background:#5beaca22;box-shadow:0 0 0 300px #040e1c88';
  nav.append(preview,box);root.append(nav);
  let navDrag,navTimer,navHide,navPaint;
  function overflow(){return !!scale&&(w*scale>W+.5||h*scale>H+.5)}
  function hideMap(){
    clearTimeout(navTimer);clearTimeout(navHide);clearInterval(navPaint);
    navPaint=null;navDrag=null;nav.hidden=true;
    if(preview.width)preview.width=0;
  }
  function drawMap(){
    if(!source||!enabled()||document.hidden){hideMap();return}
    if(source.readyState!==undefined&&source.readyState<2)return;
    const ctx=preview.getContext('2d');
    if(ctx)ctx.drawImage(source,0,0,preview.width,preview.height);
  }
  function alignMap(){
    if(!overflow()||!showing||!W||!H){hideMap();return}
    if(nav.hidden)return;
    const factor=Math.min(Math.min(158,W*.35)/w,Math.min(110,H*.34)/h);
    const mw=Math.max(1,Math.round(w*factor)),mh=Math.max(1,Math.round(h*factor));
    nav.style.width=mw+'px';nav.style.height=mh+'px';
    nav.style.top=(H>=215?42:6)+'px';
    if(preview.width!==2*mw||preview.height!==2*mh){
      preview.width=2*mw;preview.height=2*mh;
      drawMap();
    }
    const vw=Math.min(1,W/(w*scale)),vh=Math.min(1,H/(h*scale));
    box.style.width=vw*100+'%';box.style.height=vh*100+'%';
    box.style.left=clamp(cx-vw/2,0,1-vw)*100+'%';
    box.style.top=clamp(cy-vh/2,0,1-vh)*100+'%';
  }
  function showMap(){
    if(!showing||!enabled()||document.hidden||!overflow()||!source){hideMap();return}
    clearTimeout(navTimer);clearTimeout(navHide);
    nav.hidden=false;nav.style.opacity='1';
    alignMap();
    if(navPaint==null)navPaint=setInterval(drawMap,250);
    if(!navDrag)navTimer=setTimeout(()=>{
      nav.style.opacity='0';navHide=setTimeout(hideMap,220);
    },3000);
  }
  function moveMap(e){
    if(!navDrag||e.pointerId!==navDrag.id)return;
    if(!enabled()||document.hidden){hideMap();return}
    const r=nav.getBoundingClientRect();
    typing=null;
    cx=(e.clientX-r.left)/r.width-navDrag.dx;
    cy=(e.clientY-r.top)/r.height-navDrag.dy;
    layout();
  }
  nav.onpointerdown=e=>{
    e.preventDefault();e.stopPropagation();
    if(!enabled()||!e.isPrimary||e.button!==0||fingers.size)return;
    window.dispatchEvent(new Event('manualviewport'));
    const r=nav.getBoundingClientRect(),v=box.getBoundingClientRect();
    const inside=e.clientX>=v.left&&e.clientX<=v.right&&e.clientY>=v.top&&e.clientY<=v.bottom;
    navDrag={id:e.pointerId,dx:inside?(e.clientX-r.left)/r.width-cx:0,
      dy:inside?(e.clientY-r.top)/r.height-cy:0};
    nav.setPointerCapture(e.pointerId);
    showMap();
    if(!inside)moveMap(e);
  };
  nav.onpointermove=moveMap;
  nav.onpointerup=nav.onpointercancel=nav.onlostpointercapture=e=>{
    if(navDrag?.id!==e.pointerId)return;
    navDrag=null;showMap();changed();
  };

  const changed=()=>window.dispatchEvent(new Event('desktopchange'));
  const lens=document.createElement('canvas');
  lens.id='lens';
  lens.hidden=true;
  lens.width=0;
  lens.style.cssText='position:absolute;z-index:2;pointer-events:none;border-radius:50%;outline:2px solid white;box-shadow:0 3px 12px #0009;background:#122034';
  let magnify=false,frame,typing,edgeFrame,edgeTime;
  function clearLens(){
    cancelAnimationFrame(frame);
    frame=null;
    lens.hidden=true;
    if(lens.width)lens.width=0;
  }
  function drawLens(){
    const px=left+x*w*scale,py=top+y*h*scale;
    const d=Math.floor(Math.min(180,W-8,(H-48)/2));
    if(!magnify||cursor.hidden||document.hidden||!enabled()||!scale||d<24||
       px<0||px>W||py<0||py>H||source.readyState<2)return clearLens();
    // Sample the original video/canvas directly into a density-matched bitmap.
    const pixels=Math.round(d*clamp(window.devicePixelRatio||1,1,4));
    if(lens.width!==pixels){
      lens.style.width=lens.style.height=d+'px';
      lens.width=lens.height=pixels;
    }
    const ctx=lens.getContext('2d');
    ctx.clearRect(0,0,pixels,pixels);
    // Keep small desktop text legible even when the full screen fits in portrait.
    const span=d/Math.max(1,scale*3);
    ctx.drawImage(source,x*w-span/2,y*h-span/2,span,span,0,0,pixels,pixels);
    lens.style.left=clamp(px-d/2,4,W-d-4)+'px';
    lens.style.top=(py>=H/2?py-d-20:py+20)+'px';
    lens.hidden=false;
    frame=requestAnimationFrame(drawLens);
  }
  let focusTarget=null;
  function layout(){
    clearLens();
    [w,h]=size();
    W=root.clientWidth; H=root.clientHeight;
    if(!w||!h||!W||!H){hideMap();return}
    minimum=Math.min(W/w,H/h);
    if(focusTarget&&!typing){
      const [l,t,rw,rh]=focusTarget;
      geometry='free';zoom=clamp(Math.min(W/(w*rw),H/(h*rh))/minimum,1,12);
      cx=l+rw/2;cy=t+rh/2;
    }
    // Android can resize the viewport again after the IME gains focus.
    if(typing){
      zoom=Math.min(64,Math.max(2,typing.scale/minimum));
      cx=x;cy=y;
    }
    scale=geometry==='original'?1:minimum*zoom;
    const offset=(view,span,center)=>span<=view?(view-span)/2:clamp(view/2-center*span,view-span,0);
    left=offset(W,w*scale,cx);
    top=offset(H,h*scale,cy);
    cx=(W/2-left)/(w*scale);
    cy=(H/2-top)/(h*scale);
    render(left,top,scale,geometry);
    if(showing&&control&&enabled())window.dispatchEvent(new Event('desktopviewport'));
    position();
    alignMap();
  }
  function position(){
    if(magnify&&frame==null)drawLens();
    cursor.style.left=left+x*w*scale+'px';
    cursor.style.top=top+y*h*scale+'px';
  }
  function emit(kind){
    if(!control||!enabled())return;
    send({kind,x,y});
    const feedback={click:0,double:0,right:1,down:2,up:3}[kind];
    if(feedback!==undefined){
      if(window.DesktopPreferences?.haptic)window.DesktopPreferences.haptic(feedback);
      else navigator.vibrate?.(feedback===2?25:10);
    }
  }
  function move(nx,ny,kind){
    x=clamp(nx,0,1); y=clamp(ny,0,1);
    cursor.hidden=false;
    const px=left+x*w*scale,py=top+y*h*scale;
    const dx=px-clamp(px,Math.min(36,W/3),W-Math.min(36,W/3));
    const dy=py-clamp(py,Math.min(36,H/3),H-Math.min(36,H/3));
    if(mode==='trackpad'&&(dx||dy)&&(kind!=='drag'||px<0||px>W||py<0||py>H)){
      cx+=dx/(w*scale); cy+=dy/(h*scale);
      layout();
    }else position();
    if(kind)emit(kind);
    if(kind==='drag'&&edgeFrame==null){
      edgeTime=performance.now();
      edgeFrame=requestAnimationFrame(panEdge);
    }
  }
  function stopEdge(){
    cancelAnimationFrame(edgeFrame);
    edgeFrame=null;
  }
  // Keep the grabbed point under the finger (or relative cursor) while
  // revealing more desktop, even when there are no further touchmove events.
  function panEdge(now){
    edgeFrame=null;
    if(state!=='drag'||!enabled()||document.hidden)return;
    const dt=clamp(now-edgeTime,1,40);
    const advance=(pixel,view,span,offset)=>{
      if(span<=view)return 0;
      const margin=Math.min(36,view/4);
      const pressure=clamp((pixel-clamp(pixel,margin,view-margin))/margin,-1,1);
      return clamp(pressure*dt*.5,offset,span-view+offset)/span;
    };
    const dx=advance(left+x*w*scale,W,w*scale,left);
    const dy=advance(top+y*h*scale,H,h*scale,top);
    if(Math.abs(dx)+Math.abs(dy)<1e-9)return;
    cx+=dx;cy+=dy;
    layout();
    move(x+dx,y+dy,'drag');
  }
  const fingers=new Map(), moved=new Set();
  let surface=null;
  const navigating=()=>!control||mode==='pan'||(mode==='trackpad'&&surface===root);
  let state,origin,last,timer,tapTimer,pending=false,started;
  let acceleration=1,glide,velocity,swipe;
  function stopGlide(){cancelAnimationFrame(glide);glide=null;velocity=null}
  function coast(){
    if(!velocity||velocity.count<3||performance.now()-velocity.at>75||Math.hypot(velocity.x,velocity.y)<.35)return;
    const start=performance.now();
    let previous=start;
    function step(now){
      if(!velocity||document.hidden||!enabled()||now-start>390||fingers.size)return stopGlide();
      if(now<=previous){glide=requestAnimationFrame(step);return}
      const multiplier=Math.min(24,now-previous)*Math.exp(-(now-start)/115);
      previous=now;
      const dx=Math.round(velocity.x*multiplier),dy=Math.round(velocity.y*multiplier);
      if(!dx&&!dy)return stopGlide();
      send({kind:'scroll',x:dx,y:dy});
      glide=requestAnimationFrame(step);
    }
    glide=requestAnimationFrame(step);
  }
  function flushTap(){
    clearTimeout(tapTimer);
    if(pending)emit('click');
    pending=false;
  }
  function reset(){
    stopGlide();swipe=null;hideMap();surface=null;
    pad?.classList.remove('active');
    if(hint)hint.hidden=true;
    stopEdge();
    clearLens();
    clearTimeout(timer);
    clearTimeout(tapTimer);
    pending=false;
    if(state==='zoom'||state==='pan')changed();
    if(state==='drag')emit('up');
    onReset?.();
    fingers.clear();
    state=null;
  }
  function sample(){
    const [a,b=a]=fingers.values();
    return {x:(a.x+b.x)/2,y:(a.y+b.y)/2,d:Math.hypot(a.x-b.x,a.y-b.y),time:performance.now()};
  }
  function begin(){
    clearTimeout(timer);
    origin=last=sample();
    if(!state||state==='ignore')started=origin.time;
    if(fingers.size===2){
      flushTap();
      moved.clear();
      timer=null;
      state='pair';
      return;
    }
    state='tap';
    if(navigating())return;
    if(mode==='direct'){
      const nx=(origin.x-left)/(w*scale),ny=(origin.y-top)/(h*scale);
      if(nx<0||nx>1||ny<0||ny>1){state='outside';return}
      if(Math.hypot((nx-x)*w*scale,(ny-y)*h*scale)>20)flushTap();
    }
    timer=setTimeout(()=>{
      if(state!=='tap'||!enabled())return;
      flushTap();
      state='drag';
      if(mode==='direct')move((origin.x-left)/(w*scale),(origin.y-top)/(h*scale),'down');
      else move(x,y,'down');
    },500);
  }
  function motion(force=false){
    const p=sample();
    const dx=p.x-last.x,dy=p.y-last.y;
    if(state==='tap'||state==='pair'){
      const distance=Math.hypot(dx,dy);
      const stretch=Math.abs(p.d-origin.d);
      if(Math.max(distance,stretch)<7)return;
      // WebView can report the two moving contacts in separate events.
      // Allow the second one to catch up before committing to an axis.
      if(state==='pair'&&!force&&moved.size<2){
        if(!timer)timer=setTimeout(()=>{if(enabled()&&state==='pair')motion(true)},48);
        return;
      }
      clearTimeout(timer);
      flushTap();
      if(state==='pair'&&stretch>distance&&origin.d>1)state='zoom';
      else if(navigating()||(mode==='direct'&&state==='pair'))state='pan';
      else state=state==='pair'?'scroll':'move';
    }
    if(state==='zoom'){
      if(focusTarget)window.dispatchEvent(new Event('manualviewport'));
      typing=null;
      const relative=surface===pad;
      const anchorX=relative?x:(last.x-left)/(w*scale),anchorY=relative?y:(last.y-top)/(h*scale);
      zoom=clamp(scale/ minimum*p.d/Math.max(last.d,1),1,Math.min(64,Math.max(8,2/minimum)));
      cx=anchorX+(W/2-(relative?left+x*w*scale:p.x))/(w*minimum*zoom);
      cy=anchorY+(H/2-(relative?top+y*h*scale:p.y))/(h*minimum*zoom);
      onReset?.();
      geometry=zoom===1?'fit':'free';
      layout();showMap();
    }else if(state==='scroll'){
      const dt=Math.max(8,p.time-last.time);
      velocity={x:clamp(dx*2/dt,-3,3),y:clamp(dy*2/dt,-3,3),at:p.time,count:(velocity?.count||0)+1};
      send({kind:'scroll',x:Math.round(dx*2),y:Math.round(dy*2)});
    }else if(state==='pan'){
      if(focusTarget)window.dispatchEvent(new Event('manualviewport'));
      typing=null;
      cx-=dx/(w*scale); cy-=dy/(h*scale);
      layout();showMap();
    }else{
      const speed=Math.hypot(dx,dy)/Math.max(8,p.time-last.time);
      // Low-speed precision, 1:1 near 0.45 px/ms, capped fast swipes.
      if(speed>1.7&&mode==='trackpad'&&!cursor.getAnimations?.().length)
        cursor.animate?.([{boxShadow:'0 0 0 3px #83ffdf'},{boxShadow:'0 0 0 20px #83ffdf00'}],450);
      const gain=sensitivity*clamp(1+acceleration*(-.65+2.65*speed*speed/(speed*speed+.64)),.25,4);
      if(mode==='direct')move((p.x-left)/(w*scale),(p.y-top)/(h*scale),state);
      else move(x+dx*gain/(w*scale),y+dy*gain/(h*scale),state);
    }
    last=p;
  }
  function finish(){
    stopEdge();
    clearTimeout(timer);
    if(state==='zoom'||state==='pan')changed();
    if(state==='drag')emit('up');
    else if(state==='scroll'||state==='scrollEnding'){
      // WebView may render a frame between the two releases. Wait for the
      // last finger so that frame cannot cancel inertia while one is held.
      if(fingers.size){state='scrollEnding';return}
      coast();
    }else if(state==='pair'&&timer){state='ignore';return}
    else if(navigating()){
      if(control&&mode==='trackpad'&&state==='tap'&&performance.now()-started<500){
        clearTimeout(hintTimer);hint.hidden=false;
        hintTimer=setTimeout(()=>hint.hidden=true,1400);
      }
    }else if(control&&mode!=='pan'&&performance.now()-started<500){
      if(state==='pair')emit('right');
      if(state==='tap'){
        if(mode==='direct')move((origin.x-left)/(w*scale),(origin.y-top)/(h*scale));
        else move(x,y);
        if(pending){
          clearTimeout(tapTimer);
          pending=false;
          emit('double');
        }else{
          pending=true;
          tapTimer=setTimeout(flushTap,240);
        }
      }
    }
    state='ignore';
  }
  function touch(e){
    if(nav.contains(e.target))return;
    e.preventDefault();
    e.stopImmediatePropagation();
    const onPad=e.currentTarget===pad;
    if(onPad&&nativePad&&!e.nativePad)return;
    if(onPad&&(mode!=='trackpad'||pad.hidden))return;
    if(navDrag)return;
    // All current contacts are new. A lost touchend after a three-finger
    // switch must not turn the next two-finger gesture into another swipe.
    if(e.type==='touchstart'&&fingers.size&&e.touches.length>0&&
       e.changedTouches.length===e.touches.length)reset();
    if(fingers.size&&surface!==e.currentTarget)return;
    if(e.type==='touchstart'){
      stopGlide();
      if(surface!==e.currentTarget){clearTimeout(tapTimer);pending=false}
      surface=e.currentTarget;
      if(hint)hint.hidden=true;
    }
    if(e.type==='touchcancel'||!enabled()||!w||!h){reset();return}
    const box=e.currentTarget.getBoundingClientRect();
    let dirty=false;
    for(const t of e.changedTouches){
      const id=t.identifier;
      if(e.type==='touchend'){
        if(fingers.delete(id)&&state!=='ignore')finish();
      }else if(e.type==='touchstart'||fingers.has(id)){
        if(onPad&&(t.clientX<box.left||t.clientX>=box.right||t.clientY<box.top||t.clientY>=box.bottom)){
          reset();return;
        }
        if(e.type==='touchmove')moved.add(id);
        fingers.set(id,{x:t.clientX-box.left,y:t.clientY-box.top});
        dirty=true;
      }
    }
    if(onPad)pad.classList.toggle('active',fingers.size>0);
    if(!dirty)return;
    // A contact predating pause must not turn its new partner into a tap.
    if(e.touches.length>fingers.size){reset();return}
    if(e.type==='touchstart'){
      if(onPad&&fingers.size===3&&state!=='drag'&&control){
        clearTimeout(timer);clearTimeout(tapTimer);pending=false;
        swipe=Array.from(fingers.values());state='swipe';return;
      }
      if(fingers.size>2||state==='drag'){reset();return}
      if(!state||fingers.size===1||state==='tap'||state==='move'||state==='pan'||state==='outside'||state==='scrollEnding'||e.changedTouches.length===2)begin();
    }else if(state==='swipe'&&swipe){
      const points=Array.from(fingers.values());
      const delta=points.map((p,i)=>p.x-swipe[i].x);
      if(delta.length===3&&delta.every((v,i)=>Math.abs(v)>44 && v*delta[0]>0 && Math.abs(points[i].y-swipe[i].y)<40)){
        state='ignore';swipe=null;
        window.dispatchEvent(new Event('desktopappswipe'));
      }
    }else if(state&&state!=='ignore'&&state!=='outside')motion();
  }
  for(const type of ['touchstart','touchmove','touchend','touchcancel']){
    root.addEventListener(type,touch,{capture:true,passive:false});
    pad?.addEventListener(type,touch,{capture:true,passive:false});
  }
  root.addEventListener('pointerdown',e=>{if(e.pointerType==='mouse'&&!nav.contains(e.target)){reset();cursor.hidden=true}},true);
  root.addEventListener('contextmenu',e=>e.preventDefault());
  window.addEventListener('blur',reset);
  document.addEventListener('visibilitychange',reset);
  new ResizeObserver(()=>{reset();layout();showMap()}).observe(root);
  layout();
  return window.desktopControls={
    videoResized(){
      // Adaptive video sizes can round each dimension to an even pixel.
      // Trackpad contacts are relative to the pad, not the decoded video.
      const [width,height]=size();
      const sameAspect=w&&h&&width&&height&&Math.abs(width*h-height*w)<=2*Math.max(w,h,width,height);
      if(!sameAspect||!pad||surface!==pad||mode!=='trackpad'||!enabled())reset();
      layout();showMap();
    },
    live(){showing=true;syncPad();layout();showMap()},
    showMap,get zoomed(){return magnify||overflow()},
    stop(){showing=false;reset();syncPad();clearTimeout(hintTimer)},
    region(){
      if(!scale||!overflow())return '';
      return [-left/(w*scale),-top/(h*scale),(W-left)/(w*scale),(H-top)/(h*scale)]
        .map(n=>clamp(Math.round(n*1000),0,1000)).join(',');
    },
    focusRect(rect){
      if(fingers.size||navDrag||typing)return;
      if(!Array.isArray(rect)||rect.length!==4||!rect.every(n=>Number.isInteger(n)&&n>=0&&n<=10000)||rect[2]<1||rect[3]<1)return;
      focusTarget=rect.map(n=>n/10000);layout();changed();
    },
    releaseFocus(){focusTarget=null},
    locate(){
      cx=x;cy=y;cursor.hidden=false;layout();
      cursor.animate?.([{boxShadow:'0 0 0 0 #71ffcb'},{boxShadow:'0 0 0 26px #71ffcb00'}],{duration:480,iterations:2});
    },
    snapshot(){
      const base=typing||{geometry,zoom,cx,cy};
      return [base.geometry,...[base.zoom,base.cx,base.cy,x,y].map(v=>Math.round(v*1e6)),mode,Math.round(sensitivity*10)];
    },
    typing(active){
      if(!!typing===active)return;
      reset();
      if(active){
        if(!scale)return;
        typing={geometry,zoom,cx,cy,scale};
        geometry='free';cx=x;cy=y;
      }else{
        ({geometry,zoom,cx,cy}=typing);
        typing=null;
      }
      layout();
    },
    restore(value){
      if(!Array.isArray(value)||value.length!==8)return false;
      const [view,z,u,v,a,b,input,speed]=value;
      if(!['fit','original','free'].includes(view)||!['trackpad','direct','pan'].includes(input)||
         ![z,u,v,a,b,speed].every(Number.isInteger)||z<1e6||z>64e6||(view!=='free'&&z!==1e6)||
         [u,v,a,b].some(n=>n<0||n>1e6)||speed<5||speed>30)return false;
      reset();
      typing=null;geometry=view;zoom=z/1e6;cx=u/1e6;cy=v/1e6;x=a/1e6;y=b/1e6;
      mode=input;sensitivity=speed/10;syncPad();
      cursor.hidden=!control;
      layout();changed();showMap();
      return true;
    },
    toggleLens(){
      magnify=!magnify;
      if(magnify){
        root.append(lens);
        cursor.hidden=false;
        position();
      }else clearLens();
      changed();
      return magnify;
    },
    get pointer(){return {x,y}},
    reset,layout,get active(){return !!fingers.size},get mode(){return mode},
    get geometry(){return geometry},get sensitivity(){return sensitivity},
    setMode(value){
      if(!['trackpad','direct','pan'].includes(value))return;
      reset();mode=value;syncPad();layout();changed();
    },
    setAcceleration(value){acceleration=clamp(value,0,2)},
    setSensitivity(value){
      if(Number.isFinite(value)){sensitivity=clamp(value,.5,3);changed()}
    },
    setGeometry(value){
      if(!['original','fit'].includes(value))return;
      reset();typing=null;geometry=value;zoom=1;layout();changed();showMap();
    },
    click(kind){
      if(control&&enabled()&&['click','right','double'].includes(kind)){reset();move(x,y,kind)}
    }
  };
};

// Both the tray and menu derive the green key from the focused Mac window.
const windowActions={
  normal:['最大化','+'],restored:['最大化','+'],maximized:['还原','↙'],
  fullscreen:['退出全屏','↘'],fullscreenUnsupported:['无法退出','–'],
  unavailable:['无窗口','–'],checking:['确认中','…']
};

function installWindowTools(quick,sendWindow,shortcut,enabled,pinned=false){
  if(!sendWindow&&!shortcut)return null;
  const box=document.createElement('div');
  box.className='group windowBox';
  box.innerHTML='<div class="windowCaption" role="status"></div><div class="windowRow"></div>';
  quick.after(box);
  const caption=box.firstChild;
  function action(id,title,symbol,color){
    const b=document.createElement('button');
    b.id=pinned?'bar'+id.slice(6):id;b.textContent=title;b.dataset.symbol=symbol;b.style.setProperty('--dot',color);
    box.lastChild.append(b);return b;
  }
  const close=action('windowClose','长按关闭','×','#ff8984');
  const mini=action('windowMin','最小化','−','#ffcf67');
  const max=action('windowMax','最大化','+','#78e3ab');
  const regular=box.lastChild;
  const slides=document.createElement('div');
  slides.className='windowRow';
  slides.hidden=true;
  box.append(slides);
  const buttons=['End','Prev','Next'].map((id,i)=>action('windowSlide'+id,'','',['#ff8984','#93ccff','#78e3ab'][i]));
  const groups={
    slides:[['结束放映','×','Escape'],['上一步','←','Left'],['下一步','→','Right']],
    video:[['播放暂停','▶','Space'],['快退','←','Left'],['快进','→','Right']],
    document:[['查找','⌕','Cmd+F'],['上一页','↑','PageUp'],['下一页','↓','PageDown']],
    code:[['保存','⌘','Cmd+S'],['查找','⌕','Cmd+F'],['跳到行','#','Ctrl+G']]
  };
  function setSlides(active,onEnd){
    cancel();
    slides.hidden=!active;
    regular.hidden=!!active;
    if(active){
      const kind=active===true?'slides':active;
      caption.textContent=kind==='slides'?'结束放映发送 Esc。请先点选放映画面。':'快捷键由前台应用处理。';
      groups[kind].forEach(([label,glyph,key],i)=>{
        const b=buttons[i];
        b.textContent=label;b.dataset.symbol=glyph;
        b.setAttribute('aria-label',label+'，发送 '+key);
        b.onclick=()=>{
          if(slides.hidden||!enabled()||document.hidden)return;
          const parts=key.split('+'),last=parts.pop();
          shortcut(parts,last);
          if(key==='Escape')onEnd();
        };
      });
    }else if(sendWindow)present('checking');
    else refresh();
  }
  let press,timeout,waiting=false;
  const explain={
    checking:'正在确认前台窗口',normal:'当前窗口',maximized:'已最大化',restored:'已还原',closed:'已请求关闭窗口',minimized:'已最小化',
    fullscreen:'当前窗口 · 全屏',fullscreenUnsupported:'此窗口无法自动退出全屏，请先在 Mac 退出全屏',
    busy:'窗口正在切换，请稍候',unavailable:'当前屏幕没有可操作的前台窗口',
    unsupported:'当前窗口不支持此操作',cancelled:'窗口已变化或未就绪，已取消操作'
  };
  function present(value){
    if(!Object.hasOwn(windowActions,value))return;
    const [title,symbol]=windowActions[value];
    const full=value==='fullscreen'||value==='fullscreenUnsupported';
    const disabled=['unavailable','checking','fullscreenUnsupported'].includes(value);
    if(disabled)cancelPress();
    max.dataset.fullscreen=String(full);
    max.dataset.symbol=symbol;
    if(max.textContent!==title)max.textContent=title;
    max.setAttribute('aria-label',disabled?explain[value]:full?title:title+'，长按进入全屏');
    mini.setAttribute('aria-label',full?'退出全屏后最小化':'最小化');
    close.setAttribute('aria-label',full?'长按退出全屏并关闭窗口':'长按关闭窗口');
    close.disabled=mini.disabled=max.disabled=disabled;
  }
  function cancelPress(){
    clearTimeout(press?.timer);press=null;close.classList.remove('holding');max.classList.remove('holding');
  }
  function cancel(){
    cancelPress();clearTimeout(timeout);timeout=null;waiting=false;
  }
  function request(kind){
    if(regular.hidden||!enabled()||waiting||press||(kind!=='status'&&sendWindow&&max.disabled))return;
    if(!sendWindow){
      if(kind==='close'||kind==='minimize')shortcut(['Cmd'],kind==='close'?'W':'M');
      return;
    }
    clearTimeout(timeout);timeout=null;
    if(!sendWindow(kind)){caption.textContent='连接忙，请稍后重试';return}
    waiting=kind!=='status';
    if(waiting&&max.dataset.fullscreen==='true'){
      caption.textContent='正在退出全屏…';max.textContent='退出中';
    }else if(kind==='fullscreen'){
      caption.textContent='正在进入全屏…';max.textContent='进入中';
    }
    timeout=setTimeout(()=>{
      timeout=null;waiting=false;
      present('checking');
      caption.textContent='Mac 未响应，请检查桌面端版本';
    },3500);
  }
  function result(value){
    if(regular.hidden||!sendWindow||value==='armed'||!Object.hasOwn(explain,value))return;
    // After a window disappears its successor may have different capabilities.
    const changed=['minimized','closed','cancelled','busy','unsupported'].includes(value);
    present(changed?'checking':value);
    clearTimeout(timeout);timeout=null;
    waiting=false;
    if(!enabled())return;
    caption.textContent=explain[value];
    if(changed)setTimeout(poll,300);
    if(value==='fullscreen')caption.textContent+=' · 关闭或最小化前会先退出全屏';
    else if(['normal','restored','maximized'].includes(value))caption.textContent+=' · 长按绿键进入全屏';
  }
  // A status request disarms a pending long press on the Mac. Poll only
  // the visible controls, and never interrupt a hold or an in-flight action.
  function poll(){
    if(sendWindow && enabled() && !document.hidden && !press && !waiting && !timeout)request('status');
  }
  function bindHold(button,arm,kind){
    button.oncontextmenu=e=>e.preventDefault();
    button.onpointerdown=e=>{
      if(regular.hidden||!e.isPrimary||e.button!==0||!enabled()||waiting)return;
      cancelPress();
      button.setPointerCapture(e.pointerId);
      if(sendWindow&&!sendWindow(arm))return;
      button.classList.add('holding');
      press={button,id:e.pointerId,x:e.clientX,y:e.clientY,timer:setTimeout(()=>{
        cancelPress();
        if(enabled()){request(kind);window.DesktopPreferences?.haptic?.(1)}
      },750)};
    };
    button.onpointermove=e=>{
      if(press?.id===e.pointerId&&Math.hypot(e.clientX-press.x,e.clientY-press.y)>12)cancelPress();
    };
    button.onpointerup=e=>{
      if(press?.id!==e.pointerId||press.button!==button)return;
      cancelPress();
      if(button===max)request('maximize');
    };
    button.onlostpointercapture=button.onpointercancel=e=>{
      if(press?.id===e.pointerId)cancelPress();
    };
  }
  bindHold(close,'arm','close');
  if(sendWindow)bindHold(max,'armFull','fullscreen');
  window.addEventListener('blur',cancelPress);
  document.addEventListener('visibilitychange',cancelPress);
  mini.onclick=()=>request('minimize');
  // Pointer releases are handled above. Only non-pointer activation uses click.
  max.onclick=e=>{if(e.detail===0&&!e.pointerType)request('maximize')};
  max.disabled=!sendWindow;
  if(!sendWindow){
    close.textContent='长按 ⌘W';
    close.setAttribute('aria-label','长按发送 ⌘W，可能关闭标签页');
    max.textContent='需低延迟';
    max.dataset.symbol='–';
    max.setAttribute('aria-label','最大化需要低延迟连接');
  }else present('checking');
  function refresh(){
    if(regular.hidden)return;
    cancel();
    if(!sendWindow){
      caption.textContent='兼容模式 · ⌘W 可能关闭标签页，最大化需低延迟连接';
      return;
    }
    caption.textContent='当前窗口';
    request('status');
  }
  return {refresh,poll,cancel,result,box,setSlides};
}

// The touch surface and the buttons are siblings. A drag never changes its event target.
function installPadTray({controls,enabled,shortcut,windowAction,keyboard,decorate,menu,session,prefs,guide,keySettings}){
  const pad=document.getElementById('trackpad');
  if(!pad||!shortcut)return null;
  const style=document.createElement('style');
  style.textContent=`
    #controlZone{display:flex;flex-direction:column;gap:8px;flex:0 0 53%;min-height:0;min-width:0;
      margin:0 10px max(10px,env(safe-area-inset-bottom));max-height:520px}
    #controlZone[hidden],#controlZone [hidden],#trayEditor[hidden]{display:none!important}
    #controlZone #trackpad{flex:1 1 0;max-width:none;max-height:none;margin:0;min-height:0;min-width:0}
    #controlZone button{flex:1;min-width:0;min-height:46px;display:flex;justify-content:center;align-items:center;
      gap:6px;white-space:normal;font:500 13px/1.2 system-ui;border:1px solid #34475f;background:#19273a;
      padding:4px 1px;color:#ebf4ff;border-radius:13px;touch-action:none;user-select:none;-webkit-user-select:none}
    #controlZone button:active,#controlZone [aria-pressed=true]{background:#214940;border-color:#74ddc4;color:#94f6d6}
    #controlZone button:disabled{opacity:.52}
    #controlZone .windowCaption{display:none}
    #controlZone .windowRow,#padShortcuts,#directMouse{display:flex;gap:7px;flex:none}
    #controlZone .windowRow button{position:relative;min-height:50px}
    #controlZone .windowRow button:before{content:attr(data-symbol);background:var(--dot);color:#162334;
      border-radius:50%;width:20px;height:20px;flex:none;font:600 15px/20px system-ui}
    #barClose.holding:after,#barMax.holding:after{content:'';position:absolute;left:5px;bottom:3px;height:3px;background:var(--dot);
      width:calc(100% - 10px);transform-origin:left;animation:windowHold .75s linear}
    #directLeft:before{transform:scaleX(-1)}
    #padShortcuts button:before,#directMouse button:before{content:"";background:#8fe3cd;width:19px;height:19px;flex:none;
      -webkit-mask:var(--glyph) center/contain no-repeat}
    #controlZone.direct{flex:0 0 auto;margin-top:8px}
    #trayEditor{padding:8px 12px;background:#142235}
    #tools #trayEditor label{padding:0 2px;min-height:45px;gap:12px}
    #tools #trayEditor input{width:20px;height:20px;flex:none;accent-color:#84e6c5}
    #trayEditor .sortRow{display:flex;align-items:center;border-top:1px solid #ffffff10}
    #trayEditor .sortRow label{flex:1}
    #trayEditor .grip{touch-action:none;color:#98b4cc;font-size:20px}
    #trayEditor .moving{background:#244438}
    #trayEditor .target{box-shadow:inset 0 2px #8fe3cd}
    #trayEditor small{padding:4px 0 8px}
    @media(orientation:landscape){
      #controlZone{flex:0 0 clamp(196px,30%,360px);max-height:none;margin:7px max(8px,env(safe-area-inset-right)) 7px 0;gap:6px}
      #controlZone.direct{width:70px;align-self:center;margin:0 8px 0 10px}
      #controlZone.direct .windowRow,#directMouse{flex-direction:column;gap:5px}
      #controlZone .windowRow,#padShortcuts{gap:5px}
      #controlZone .windowRow button,#padShortcuts button{flex-direction:column;font-size:12px;gap:3px;min-height:50px}
      #controlZone.direct .windowRow button,#directMouse button{min-height:clamp(46px,16vh,68px)}
      #controlZone .padHelp{display:none}
    }
    @media(max-width:340px){
      #controlZone .windowRow button,#padShortcuts button{flex-direction:column;font-size:12px;gap:3px}
      #controlZone .padHelp{display:none}
    }
    @media(max-height:555px) and (orientation:portrait){#controlZone{flex-basis:57%}#controlZone .padHelp{display:none}}
    @media(max-height:285px) and (orientation:landscape){
      #controlZone.direct{width:auto;flex-direction:row;align-items:center}
      #controlZone.direct .windowRow button,#directMouse button{width:60px;min-height:44px;font-size:12px}
      #controlZone:not(.direct){display:grid;grid-template-columns:1fr 52px;grid-template-rows:auto 1fr;flex-basis:clamp(222px,38%,340px)}
      #padShortcuts{grid-column:1;grid-row:1}
      #controlZone #trackpad{grid-column:1;grid-row:2}
      #controlZone .windowBox{grid-column:2;grid-row:1/3}
      #controlZone .windowRow{height:100%;flex-direction:column}
      #controlZone .windowRow button,#padShortcuts button{min-height:44px;font-size:11px;padding:0}
      #controlZone .windowRow button:before,#padShortcuts button:before{width:16px;height:16px;line-height:16px}
      #controlZone #trackpad svg{display:none}
      #controlZone:not(.direct):has(.windowBox[hidden]){grid-template-columns:1fr 0}
    }
    #controlZone #padShortcuts button,#controlZone #directMouse button{
      flex-direction:column;font-size:12px;gap:3px;min-height:50px;white-space:nowrap}
    #controlZone :is(#fit,#pad-s,#magnify,#pad-k,#keyboard){font-size:11px}
    #padShortcuts,#directMouse{gap:5px}
    @media(orientation:portrait) and (max-width:339px),(orientation:landscape) and (max-width:1060px){
      #controlZone #padShortcuts{display:grid;grid-template-columns:repeat(3,minmax(0,1fr))}
      #controlZone #padShortcuts button{min-height:44px;flex-direction:row;gap:3px}
    }
    @media(orientation:landscape) and (max-width:820px){
      #controlZone #padShortcuts button{flex-direction:column;font-size:11px;padding:1px}
    }
    @media(orientation:landscape) and (max-height:450px){
      #controlZone.direct{flex-direction:row;width:auto;align-items:center}
      #controlZone #directMouse{display:grid;grid-template-columns:repeat(2,56px)}
      #controlZone #directMouse button,#controlZone.direct .windowRow button{
        min-height:46px;width:56px;padding:1px;font-size:11px}
      #controlZone #directMouse #fit{grid-column:1/3;width:auto;flex-direction:row}
    }
    @media(orientation:landscape) and (min-height:451px){
      #controlZone.direct .windowRow button{min-height:50px}
    }
    /* A resized portrait IME can leave a viewport wider than it is tall.
       Keep the portrait controls in place and reserve space for the desktop. */
    #desktopStage.imePortrait{flex-direction:column}
    #desktopStage.imePortrait #controlZone:not(.direct){
      padding-top:12px;display:flex;flex-direction:column;flex:0 0 var(--tray-height);max-height:calc(100% - clamp(90px,29%,166px));
      margin:0 10px max(10px,env(safe-area-inset-bottom));gap:8px}
    #desktopStage.imePortrait #controlZone .windowRow{height:auto;flex-direction:row;gap:7px}
    #desktopStage.imePortrait #controlZone .windowRow button{min-height:50px}
    @media(min-width:340px){
      #desktopStage.imePortrait #controlZone #padShortcuts button{min-height:50px}
      #desktopStage.imePortrait #controlZone #padShortcuts{display:flex}
    }
    @media(max-width:339px) and (max-height:430px), (max-height:330px){
      #desktopStage.imePortrait #controlZone:not(.direct){
        padding-top:0;gap:4px;margin:0 4px 4px;max-height:calc(100% - 68px)}
      #desktopStage.imePortrait #controlZone #padShortcuts{display:flex;gap:2px}
      #desktopStage.imePortrait #controlZone #padShortcuts button,
      #desktopStage.imePortrait #controlZone .windowRow button{
        min-height:44px;flex-direction:column;font-size:11px;gap:2px;padding:1px}
      #desktopStage.imePortrait #trackpad>div{gap:0}
      #desktopStage.imePortrait #trackpad svg{display:none}
    }
    @media(orientation:landscape) and (max-height:245px){
      #desktopStage.imeWide #controlZone:not(.direct){flex-basis:clamp(342px,44%,398px);margin-block:2px}
      #desktopStage.imeWide #controlZone #padShortcuts{display:flex;gap:2px}
      #desktopStage.imeWide #controlZone #padShortcuts button{font-size:11px;padding:0;flex-direction:column}
      #desktopStage.imeWide #trackpad svg{display:none}
    }
    @media(orientation:portrait) and (max-width:300px){
      #controlZone #directMouse button{font-size:11px;padding-inline:0}
    }
  `;
  document.head.append(style);
  const create=(parent,tag,id,text)=>{
    const node=document.createElement(tag);
    if(id)node.id=id;
    if(text)node.textContent=text;
    parent.append(node);
    return node;
  };
  const zone=document.createElement('div');zone.id='controlZone';zone.hidden=true;
  pad.before(zone);
  const bar=create(zone,'div','padShortcuts');
  zone.append(pad);
  const allowed=()=>enabled()&&!zone.hidden&&menu.hidden&&guide.hidden&&!document.hidden;
  const mouse=create(zone,'div','directMouse');
  for(const [id,label,kind] of [['directLeft','左键','click'],['directRight','右键','right']]){
    const key=decorate(create(mouse,'button',id,label),'mouse');
    key.onclick=()=>{
      if(allowed()&&!mouse.hidden&&controls.mode==='direct'&&!controls.active)controls.click(kind);
    };
    key.oncontextmenu=e=>e.preventDefault();
  }
  const lens=document.getElementById('magnify'),fit=document.getElementById('fit');
  mouse.append(keyboard);
  let showSlides=false;
  const windows=installWindowTools(mouse,windowAction,shortcut,()=>allowed()&&!windows.box.hidden,true);
  const keys='ksop',names={k:'键盘',s:'上个应用',o:'总览',p:'遮罩'};
  const icons={k:'keyboard',s:'switchApp',o:'overview',p:'curtain'};
  const actions={k:()=>keyboard.click(),s:()=>shortcut(['Cmd'],'Tab'),o:()=>windowAction?shortcut([],'MissionControl'):shortcut(['Ctrl'],'Up'),
    p:()=>document.getElementById('curtainToggle')?.click()};
  const buttons={};
  for(const id of keys){
    const b=buttons[id]=decorate(create(bar,'button','pad-'+id,names[id]),icons[id]);
    if(id==='o')b.setAttribute('aria-label','窗口总览 · 打开 Mac 调度中心');
    b.onclick=()=>{
      if(!allowed())return;
      controls.reset();actions[id]();
    };
    b.oncontextmenu=e=>e.preventDefault();
  }
  const editor=create(session,'div','trayEditor');
  editor.style.order=9;editor.hidden=true;
  const setup=decorate(create(session,'button','traySetup','自定义快捷栏'),'customize');
  setup.style.order=8;
  setup.onclick=()=>{
    editor.hidden=!editor.hidden;
    setup.setAttribute('aria-expanded',String(!editor.hidden));
    if(!editor.hidden)editor.scrollIntoView({block:'nearest'});
  };
  const landscape=matchMedia('(orientation: landscape)');
  let order,visible,groups,live=false;
  let pinnedWidth=0;
  const stage=zone.parentElement;
  function pinTray(){
    if(pinnedWidth || controls.mode!=='trackpad')return;
    pinnedWidth=innerWidth;
    zone.style.setProperty('--tray-height',zone.getBoundingClientRect().height+'px');
    zone.style.flexBasis='';
    stage.classList.add(landscape.matches?'imeWide':'imePortrait');
  }
  function unpinTray(){
    if(!pinnedWidth)return;
    const wide=stage.classList.contains('imeWide');
    pinnedWidth=0;
    stage.classList.remove('imePortrait','imeWide');
    zone.style.removeProperty('--tray-height');
    if(landscape.matches!==wide)load();
  }
  window.addEventListener('resize',()=>{
    if(pinnedWidth && innerWidth!==pinnedWidth)unpinTray();
  });
  const grip=create(zone,'div','padResize');
  grip.setAttribute('aria-label','拖动调整触摸板尺寸');
  let resizing=null;
  function applyPad(){
    const ratio=prefs?.padSize?.(landscape.matches)||0;
    const limit=landscape.matches?'196px':'240px';
    zone.style.flexBasis=ratio&&controls.mode==='trackpad'&&!pinnedWidth?'max('+limit+','+ratio+'%)':'';
  }
  grip.onpointerdown=e=>{
    if(!allowed()||!e.isPrimary)return;
    e.preventDefault();controls.reset();grip.setPointerCapture(e.pointerId);resizing=e.pointerId;
  };
  grip.onpointermove=e=>{
    if(e.pointerId!==resizing)return;
    const r=stage.getBoundingClientRect(),w=landscape.matches;
    const amount=w?(r.right-e.clientX)/r.width:(r.bottom-e.clientY)/r.height;
    const n=Math.min(w?53:68,Math.max(w?Math.max(26,19600/r.width):Math.max(34,24000/r.height),Math.round(amount*100)));
    zone.style.flexBasis=Math.round(n)+'%';
  };
  grip.onpointerup=e=>{
    if(e.pointerId===resizing&&zone.style.flexBasis.endsWith('%'))prefs?.savePadSize?.(landscape.matches,parseInt(zone.style.flexBasis)||0);
    resizing=null;
  };
  grip.onpointercancel=()=>{resizing=null;applyPad()};
  const local=[null,null];
  function sync(){
    const track=controls.mode==='trackpad';
    if(resizing===null)applyPad();
    // Reuse the same controls so pressed state and scale labels survive mode changes.
    const tools=track?bar:mouse;
    if(fit.parentNode!==tools || tools.lastChild!==fit)tools.append(lens,fit);
    const editing=!document.getElementById('keyDock').hidden;
    for(const key of [buttons.k,keyboard]){
      key.setAttribute('aria-pressed',String(editing));
      key.textContent=editing?'收起键盘':'键盘';
    }
    bar.hidden=!track||!groups[0];
    for(const id of keys)buttons[id].hidden=!visible[keys.indexOf(id)]||(!windowAction&&id==='p');
    mouse.hidden=controls.mode!=='direct';
    windows.box.hidden=!groups[1]&&!showSlides;
    zone.classList.toggle('direct',!track);
    zone.hidden=!live||(!track&&mouse.hidden&&windows.box.hidden);
  }
  function save(){
    const value=order.join('')+':'+visible.map(Number).join('')+':'+groups.map(Number).join('');
    local[+landscape.matches]=value;prefs?.saveTray?.(landscape.matches,value);
  }
  function apply(){
    for(const id of order)bar.append(buttons[id]);
    sync();
  }
  function check(parent,text,list,index){
    const l=create(parent,'label'),c=create(l,'input');
    c.type='checkbox';c.checked=list[index];l.append(document.createTextNode(text));
    c.onchange=()=>{list[index]=c.checked;save();apply()};
  }
  function configure(){
    editor.replaceChildren();
    create(editor,'small','', (landscape.matches?'横屏':'竖屏')+'布局 · 按住右侧手柄拖动排序');
    ['常用快捷键','窗口控制'].forEach((name,i)=>check(editor,name,groups,i));
    for(const id of order){
      const row=create(editor,'div');row.className='sortRow';row.dataset.id=id;
      check(row,names[id],visible,keys.indexOf(id));
      const grip=create(row,'button','','☰');grip.className='grip';
      grip.setAttribute('aria-label','拖动排序，点按上移'+names[id]);
      let target,moved=false;
      const reorder=to=>{
        const from=order.indexOf(id);
        if(to<0||to===from)return;
        order.splice(from,1);order.splice(to,0,id);
        save();apply();configure();
      };
      grip.onpointerdown=e=>{
        if(!e.isPrimary)return;
        grip.setPointerCapture(e.pointerId);target=null;moved=false;row.classList.add('moving');
      };
      grip.onpointermove=e=>{
        if(!grip.hasPointerCapture(e.pointerId))return;
        const over=document.elementFromPoint(e.clientX,e.clientY)?.closest('.sortRow');
        target?.classList.remove('target');target=over;
        if(over&&over!==row){moved=true;over.classList.add('target')}
      };
      grip.onpointercancel=()=>{row.classList.remove('moving');target?.classList.remove('target');moved=true};
      grip.onpointerup=()=>{
        row.classList.remove('moving');target?.classList.remove('target');
        if(moved&&target)reorder(order.indexOf(target.dataset.id));
      };
      grip.onclick=()=>{if(!moved)reorder((order.indexOf(id)+3)%4)};
    }
    keySettings?.configure(editor);
  }
  function load(){
    const raw=local[+landscape.matches]||prefs?.tray?.(landscape.matches)||'ksop:1111:11';
    const [ids,flags,rows]=raw.split(':');
    order=[...ids];visible=[...flags].map(Number);groups=[Number(rows[0]),Number(rows.at(-1))];
    configure();apply();
  }
  function curtain(state,blocked){
    const b=buttons.p;
    b.disabled=!blocked&&(state==='unknown'||state==='pending');
    b.setAttribute('aria-pressed',String(state==='on'));
    b.textContent=blocked?'授权':({on:'关遮罩',off:'开遮罩',pending:'确认中',unknown:'待确认'})[state];
    b.setAttribute('aria-label',blocked?'隐私遮罩 · 查看授权说明':'隐私遮罩 · '+b.textContent);
  }
  curtain('unknown',true);load();
  landscape.addEventListener('change',()=>{
    if(pinnedWidth && innerWidth===pinnedWidth)return;
    controls.reset();windows.cancel();load();
  });
  window.addEventListener('desktopchange',sync);
  new MutationObserver(sync).observe(document.getElementById('keyDock'),{attributes:true,attributeFilter:['hidden']});
  return {
    pinTray,unpinTray,
    setSlides(active,onEnd){showSlides=active;windows.setSlides(active,onEnd);sync()},
    live(){live=true;sync()},
    stop(){live=false;windows.cancel();sync()},
    cancel:()=>{windows.cancel();controls.reset()},
    curtain,
    result:windows.result,poll:windows.poll,rowHidden:()=>windows.box.hidden&&menu.hidden,
    refresh(){if(allowed()&&!windows.box.hidden)windows.refresh()}
  };
}

window.installDesktopToolbar=function({controls,control,enabled,editor,shortcut,clear,exit,pan,clipboard,requestDisplays,windowAction,toolsRequest}){
  const get=id=>document.getElementById(id);
  const header=document.querySelector('header'), footer=document.querySelector('footer');
  const input=editor.querySelector('input');
  let [seen,right,height,direct,speed]=(window.DesktopPreferences?.load()||'0,1,62,0,10').split(',').map(Number);
  const prefs=window.DesktopPreferences;
  const save=()=>prefs?.save([seen,right,height,direct,speed].join(','));
  const orient=matchMedia('(orientation: landscape)');
  let wide=orient.matches;
  const stored=prefs?.geometryFor?.(wide)||prefs?.loadMachine?.()||'';
  const [view,z,mode]=stored.split(',');
  const center=(prefs?.centerFor?.(wide)||prefs?.center?.()||'500000,500000').split(',').map(Number);
  const restored=stored&&controls.restore([view,Number(z),center[0],center[1],500000,500000,
    mode==='pan'&&!pan?'trackpad':mode,speed]);
  // Never write temporary IME geometry or cursor coordinates to disk.
  let saved=stored,focus=false,prior=null,focusKey,focusTimer;
  function stopFocus(restore=true){
    if(!focus)return;
    focus=false;controls.releaseFocus();
    focusKey.dataset.value='关闭';
    clearTimeout(focusTimer);
    if(restore&&prior)controls.restore(prior);
    prior=null;
  }
  window.addEventListener('manualviewport',()=>stopFocus(false));
  get('fit').addEventListener('click',()=>stopFocus(false),true);
  function requestRect(){
    if(!focus||!enabled()||document.hidden||controls.active)return;
    toolsRequest('rect');
  }
  function orientation(){
    if(!prefs?.geometryFor||!dock.hidden||wide===orient.matches)return;
    stopFocus(false);
    wide=orient.matches;
    const [g,z,m]=(prefs.geometryFor(wide)||'fit,1000000,trackpad').split(',');
    const [u,v]=prefs.centerFor(wide).split(',').map(Number);
    const snap=controls.snapshot();
    controls.restore([g,+z,u,v,snap[4],snap[5],m==='pan'&&!pan?'trackpad':m,speed]);
  }
  orient.addEventListener('change',orientation);
  function remember(){
    const [geometry,zoom,u,v,,,inputMode]=controls.snapshot();
    if(focus)return;
    if(enabled()&&prefs?.saveView){
      prefs.saveView(wide,[geometry,zoom,inputMode].join(','),u,v);
      return;
    }
    if(enabled()&&u>=0&&v>=0)prefs?.saveCenter?.(u,v);
    const next=[geometry,zoom,inputMode].join(',');
    if(next!==saved){
      prefs?.saveMachine?.(next);
      saved=next;
    }
  }
  const style=document.createElement('style');
  style.textContent=`
    #launcher,#tools,#guide,#keyDock{position:fixed;z-index:5;background:#111c2c;color:#edf5ff;
      border:1px solid #364558;box-shadow:0 8px 32px #0005}
    #launcher{height:48px;width:48px;padding:0;border-radius:50%;touch-action:none;font-size:23px;color:#88e5c8}
    #toolShade{position:fixed;inset:0;z-index:4;background:#02091166;touch-action:none}
    #tools{--mint:#80e5c3;--tile:#1e2c40;--soft:#aac0d9;position:fixed;bottom:0;left:50%;transform:translateX(-50%);
      width:min(100%,456px);max-height:94vh;max-height:94dvh;display:flex;flex-direction:column;
      border-radius:24px 24px 0 0;padding:0 16px max(12px,env(safe-area-inset-bottom));font:14px/1.35 system-ui}
    #tools [hidden],#toolShade[hidden],#tools[hidden]{display:none!important}
    #tools button{min-width:44px;min-height:46px;padding:8px}
    #keyDock button{min-width:48px;min-height:48px;padding:9px}
    #tools button{white-space:normal;color:inherit;font:inherit;background:transparent;border:0;touch-action:manipulation}
    #tools button:active{filter:brightness(1.3);background-color:#ffffff12}
    #tools button:disabled{color:#96a9be}
    #tools .toolHead{display:flex;align-items:center;gap:6px;min-height:62px;flex:none}
    #tools .toolHead strong{font-size:18px;letter-spacing:.5px}
    #tools .toolHead span{color:var(--mint);font-weight:500;background:#1a393a;border-radius:20px;padding:4px 10px;font-size:12px}
    #tools .toolHead #launcher{position:static;margin-left:auto;border:none;box-shadow:none;color:#c9d5e6;font:24px/1 system-ui}
    #toolBody{overflow:auto;overscroll-behavior:contain;min-height:0;scrollbar-width:thin;scrollbar-color:#566b87 transparent}
    #tools .quick{display:flex;gap:8px;margin-bottom:12px}
    #tools .quick button{flex:1;min-width:0;min-height:68px;display:flex;align-items:center;justify-content:center;
      flex-direction:column;gap:5px;background:var(--tile);font-size:13px;border-radius:14px;padding:7px 1px}
    #tools [data-icon]:before{content:"";width:21px;height:21px;flex:none;background:var(--soft);-webkit-mask:var(--glyph) center/contain no-repeat}
    #tools .quick button:before{background:var(--mint);width:23px;height:23px}
    #tools button[aria-pressed=true],#tools .selected{background:#1f4946;color:var(--mint)}
    #tools .group{border-radius:16px;background:#19273a;overflow:hidden;margin-bottom:12px}
    #tools .group:empty,#displayChoices:empty{display:none}
    #tools .modes{display:flex;gap:4px;padding:4px;background:#0a1321;border-radius:12px;margin:10px 10px 0}
    #tools .keyChoices{display:grid;grid-template-columns:repeat(auto-fit,minmax(60px,1fr));gap:5px}
    #tools .keyChoices button{border:1px solid #34475f;border-radius:10px;padding:2px}
    #tools #windowChoices{padding:4px 10px 10px;font-size:13px;color:var(--soft)}
    #tools #windowChoices button{display:block;width:100%;margin-top:5px;border-radius:10px;text-align:left;
      background:#24354a;color:#edf5ff;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
    #tools #sceneChoices{margin:0 0 10px}
    #tools #sceneChoices button,#tools #actionModes button{padding:4px 2px;font-size:13px}
    #tools #actionModes{margin:0 0 10px}
    #tools .modes button{flex:1;border-radius:9px;min-height:46px;color:var(--soft)}
    #tools .modes button[aria-pressed=true]{color:#102922;background:var(--mint);font-weight:600}
    #tools label{display:flex;align-items:center;gap:12px;min-height:52px;padding:0 14px;color:var(--soft);font-size:13px}
    #tools input{min-width:0;width:0;flex:1;padding:0;height:40px;outline:none;accent-color:var(--mint)}
    #tools #pointerTuning{width:100%;display:flex;justify-content:space-between;align-items:center;
      padding:0 14px;min-height:48px;color:var(--soft);font-size:13px}
    #tools #pointerTuning:after{content:attr(data-value);color:var(--mint)}
    #tools #pointerRows label{display:grid;grid-template-columns:4.5em minmax(0,1fr) 3.5em;gap:8px}
    #tools #pointerRows input{width:100%;padding:0;margin:0}
    #tools #pointerRows output{text-align:right}
    #tools output{font-variant-numeric:tabular-nums;color:#e7effb}
    #tools .toolList{display:flex;flex-direction:column}
    #tools .toolList>button,#tools #details{padding:10px 14px;display:flex;align-items:center;gap:12px;text-align:left;
      min-height:48px;border-radius:0;line-height:1.4;font-size:14px;margin:0}
    #tools .toolList>button:not(:first-child){border-top:1px solid #ffffff0c}
    #tools .toolList>button:after{content:"›";font-size:19px;line-height:1;margin-left:auto;color:#859bb5}
    #tools .toolList>button[data-value]:after{content:attr(data-value);font-size:13px;line-height:1.4;text-align:right;color:var(--mint);max-width:52%;overflow-wrap:anywhere}
    #tools #curtainToggle:disabled:after{color:#c6cedd}
    #tools #displayChoices{padding:6px 10px;color:var(--soft);text-align:center}
    #tools #displayChoices:not(:empty){display:grid;grid-template-columns:repeat(auto-fit,minmax(115px,1fr));gap:8px}
    #tools #displayChoices button{padding:8px;margin:0;background:#283c52}
    #tools #displayChoices img{display:block;width:100%;height:72px;object-fit:contain;margin-bottom:5px}
    #padResize{display:grid;place-items:center;touch-action:none;position:absolute;inset:-12px 30% auto;height:24px;z-index:3}
    #padResize:before{content:'';width:46px;height:4px;border-radius:6px;background:#7793ac}
    #controlZone{position:relative}
    #desktopStage:not(.imePortrait):not(.imeWide) #controlZone:not(.direct){padding-top:12px}
    @media(orientation:landscape){
      #desktopStage:not(.imePortrait):not(.imeWide) #controlZone:not(.direct){padding:0 0 0 12px}
    }
    @media(max-height:300px){
      #desktopStage:not(.imePortrait):not(.imeWide) #controlZone:not(.direct){padding:0}
    }
    #controlZone.direct #padResize,#desktopStage.imeWide #padResize,#desktopStage.imePortrait #padResize{display:none}
    @media(orientation:landscape){#padResize{inset:30% auto 30% -12px;width:24px;height:auto}#padResize:before{width:4px;height:40px}}
    @media(max-height:300px){#padResize{display:none}}
    #tools #keyScope{color:var(--mint);padding-inline:0}
    #customKeys select{background:#233549;color:inherit;border-radius:10px;min-height:44px;padding:6px;border:0;max-width:100%}
    #customKeys{display:flex;flex-wrap:wrap;gap:6px;align-items:center}
    #customKeys button{border-radius:10px;background:#263950}
    #tools #displayChoices button:disabled{color:var(--mint)}
    #tools .toolFoot{display:flex;gap:10px;flex:none;align-items:center}
    #tools .toolFoot button{flex:1;display:flex;align-items:center;justify-content:center;gap:8px;border-radius:13px}
    #tools #exit,#tools #end{background:#422730;color:#ffb8bc;font-weight:600}
    #tools .toolHead strong,#tools .toolHead span{overflow-wrap:anywhere}
    #tools .toolHead #launcher{flex:none}
    #tools .toolFoot{padding-top:5px;border-top:1px solid #ffffff0b}
    @media(max-width:330px){
      #tools .quick{gap:5px}
      #tools .quick button{font-size:12px}
      #tools .toolHead strong{font-size:16px}
      #tools .toolHead span{padding:4px 6px}
    }
    @media(max-height:300px){
      #tools .toolHead{min-height:44px}
      #tools .quick button{min-height:52px;gap:2px}
      #tools .toolFoot{padding:0}
    }
    #tools #exit:before,#tools #end:before{background:currentColor;width:18px;height:18px}
    #tools small{display:block;color:var(--soft);font-size:12px;line-height:1.5;margin:0;padding:0 5px 10px}
    #tools #stats{display:none}
    #tools .windowBox{padding:9px 10px 7px}
    #tools .windowCaption{font-size:12px;color:var(--soft);margin-left:4px;line-height:1.5}
    #tools .windowRow{display:flex;align-items:center}
    #tools .windowRow button{position:relative;font-size:13px;display:flex;align-items:center;justify-content:center;
      gap:6px;padding:0 2px;min-width:0;flex:1;min-height:48px;border-radius:0;touch-action:none;user-select:none}
    #tools .windowRow button+button{border-left:1px solid #324153}
    #tools .windowRow button:before{content:attr(data-symbol);font:600 15px/20px system-ui;flex:none;
      width:20px;height:20px;color:#132031;border-radius:50%;background:var(--dot)}
    #tools .windowRow button:disabled{opacity:.55}
    #windowClose.holding:after,#windowMax.holding:after{content:'';position:absolute;left:4px;bottom:0;height:3px;background:var(--dot);
      width:calc(100% - 8px);transform-origin:left;animation:windowHold .75s linear}
    @keyframes windowHold{from{transform:scaleX(0)}to{transform:scaleX(1)}}
    #tools:not(.windowsOnly) .windowBox,#tools .quick:empty{display:none}
    #tools.windowsOnly .quick,#tools.windowsOnly .gestures,#tools.windowsOnly .toolList,
    #tools.windowsOnly .toolFoot,#tools.windowsOnly small,#tools.windowsOnly .toolHead span{display:none}
    #tools.windowsOnly{width:min(350px,96vw);border-radius:20px;bottom:8px;padding:0 12px}
    #tools.windowsOnly .toolHead{min-height:48px}
    #tools.windowsOnly .windowBox{margin-bottom:10px}
    @media(max-width:350px){#tools .windowRow button{font-size:12px;gap:3px}#tools .windowBox{padding-inline:4px}}
    #guide{width:min(310px,96vw);border-radius:18px;max-height:94dvh;overflow:auto}
    @media(orientation:landscape) and (min-width:500px){
      #tools{width:min(368px,65vw);left:auto;right:0;transform:none;max-height:100vh;max-height:100dvh;
        border-radius:20px 0 0 20px;padding:0 14px 8px}
      #tools[data-side=left]{left:0;right:auto;border-radius:0 20px 20px 0}
      #tools .toolHead{min-height:50px}
    }
    #tools.editing{inset:6px auto auto 6px;transform:none;width:auto;padding:0;border-radius:14px}
    #tools.editing[data-side=right]{right:6px;left:auto}
    #tools.editing .toolHead{min-height:0}
    #tools.editing :is(#toolBody,.toolFoot,strong,span){display:none}
    #guide{top:50%;left:50%;transform:translate(-50%,-50%);line-height:1.75;padding:18px}
    #guide b{display:block;color:#94e9d3;font-size:17px;margin-bottom:6px}
    #dismiss{display:block;width:100%;margin-top:12px;background:#98dfd0;color:#102339}
    #keyDock{position:relative;flex:none;max-height:75dvh;overflow:auto}
    #keyDock form,#keyDock #typing{position:absolute;inset:0 auto auto 0;padding:0;width:1px;height:1px;overflow:hidden;pointer-events:none}
    #keyDock input{opacity:0;padding:0;width:1px;height:1px}
    #keyStrip{display:flex;overflow-x:auto;gap:4px;padding:4px;scrollbar-width:none}
    #keyStrip button[aria-pressed=true]{color:#07211d;background:#94e9d3}
    #keyStrip [data-locked=true]::after{content:' •'}
    #keyStrip button{flex:none;touch-action:manipulation;user-select:none}
    @media(max-width:350px){#tools button,#keyDock button{padding-inline:6px}#tools{padding:8px}#tools label{gap:6px}}
    @media(max-height:270px){#keyDock button,#keyDock input{min-height:32px;padding:6px}}
  `;
  document.head.append(style);
  const make=(tag,id)=>{
    const el=document.createElement(tag);
    el.id=id;el.hidden=true;document.body.append(el);
    return el;
  };
  const launcher=make('button','launcher'),menu=make('section','tools');
  const guide=make('aside','guide'),dock=make('section','keyDock');
  launcher.textContent='☰';
  launcher.setAttribute('aria-label','桌面工具');
  guide.innerHTML='<b>远程桌面手势</b>'+(control?
    '触摸板上单指移动鼠标，双指滚动或捏合缩放，三指横滑切回上个应用。<br>在画面上捏合缩放，放大后单指平移。<br>直接触摸模式请用双指平移。<br>点按小地图跳转，拖动方框调整视口。<br>「上个应用」切回最近使用的应用，「总览」展开窗口供选择。<br>演示时在 ☰ 选择「放映控制」，用方向键前后翻页，Esc 结束放映。':
    '当前仅查看。单指平移，双指捏合缩放。放大后可点按小地图跳转或拖动方框。')+
    '<button id="dismiss">知道了</button>';
  get('dismiss').onclick=()=>{seen=1;save();guide.hidden=true};
  const details=get('details'),keyboard=get('keyboard');
  const button=(parent,title,action)=>{
    const b=document.createElement('button');
    b.textContent=title;b.onclick=action;parent.append(b);return b;
  };
  const paths={
    customize:'M3 4h7v7H3z M14 4h7v7h-7z M3 15h7v6H3z M14 18h7m-3.5-3.5v7',
    switchApp:'M4 7h16l-4-4M20 17H4l4 4M20 7l-4 4M4 17l4-4',
    overview:'M3 4h8v8H3z M14 4h7v5h-7z M3 15h8v5H3z M14 12h7v8h-7z',
    keyboard:'M3 5h18v14H3z M6 9h.1m3 0h.1m3 0h.1m3 0h.1m3 0h.1 M6 12h.1m3 0h.1m3 0h.1m3 0h.1m3 0h.1 M8 15h8',
    mouse:'M5 10a7 7 0 0 1 14 0v4a7 7 0 0 1-14 0z M12 3v7H5m7 0h7 M15 7l1-1',
    lens:'M17 10a7 7 0 1 0-14 0 7 7 0 1 0 14 0 M15 15l6 6 M7 10h6m-3-3v6',
    fit:'M4 9V4h5 M15 4h5v5 M20 15v5h-5 M9 20H4v-5 M9 9h6v6H9z',
    display:'M3 4h18v13H3z M12 17v3m-4 0h8',
    quality:'M3 6h10m4 0h4 M3 12h3m4 0h11 M3 18h10m4 0h4 M13 4h4v4h-4z M6 10h4v4H6z M13 16h4v4h-4z',
    audio:'M3 9h4l5-5v16l-5-5H3z M16 8q4 4 0 8 M19 5q6 7 0 14',
    clip:'M9 5H5v16h14V5h-4 M9 3h6v4H9z M9 12h6m-6 4h4',
    curtain:'M12 2l8 3v6q0 7-8 11-8-4-8-11V5z M9 12l2 2 4-5',
    info:'M21 12a9 9 0 1 1-18 0 9 9 0 1 1 18 0 M12 11v5m0-9v.3',
    stats:'M3 19h18 M6 15v-4m6 4V5m6 10V8',
    help:'M21 12a9 9 0 1 1-18 0 9 9 0 1 1 18 0 M9 9a3 3 0 1 1 4 3q-1 .5-1 1.5 M12 17v.1',
    exit:'M12 3v9 M6 6a9 9 0 1 0 12 0'
  };
  function decorate(el,icon){
    const svg='<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24"><path fill="none" stroke="black" stroke-linecap="round" stroke-linejoin="round" stroke-width="1.8" d="'+paths[icon]+'"/></svg>';
    el.dataset.icon=icon;
    el.style.setProperty('--glyph','url("data:image/svg+xml,'+encodeURIComponent(svg)+'")');
    return el;
  }
  const shade=make('div','toolShade');
  document.body.insertBefore(shade,menu);
  menu.setAttribute('aria-label','桌面控制面板');
  menu.innerHTML='<div class="toolHead"><strong>桌面控制</strong><span></span></div>'+
    '<div id="toolBody"><div class="quick"></div><div class="group gestures"><div class="modes"></div></div>'+
    '<div class="group toolList media"></div><div class="group toolList session"></div></div><div class="toolFoot"></div>';
  const head=menu.querySelector('.toolHead'), body=get('toolBody'), quick=menu.querySelector('.quick');
  const gestures=menu.querySelector('.gestures'), modes=menu.querySelector('.modes'), foot=menu.querySelector('.toolFoot');
  const media=menu.querySelector('.media'),session=menu.querySelector('.session');
  head.querySelector('span').textContent=(pan?'兼容':'低延迟')+' · '+(control?'控制':'仅查看');
  gestures.hidden=!control;
  function attach(el,icon){
    const order=['quality','display','audio','clip','curtain','stats','info'];
    el.style.order=order.indexOf(icon);
    (['quality','display','audio'].includes(icon)?media:session).append(decorate(el,icon));
  }
  function showMenu(open,windowsOnly=false){
    if(menu.hidden===!open)return;
    if(open){
      tray?.cancel();
      const stats=get('linkPanel');
      if(stats)stats.hidden=true;
    }
    menu.classList.toggle('windowsOnly',open&&windowsOnly);
    head.querySelector('strong').textContent=windowsOnly?(slideMode?(sceneNames[slideMode]||'放映控制'):'当前窗口'):'桌面控制';
    menu.hidden=shade.hidden=!open;
    launcher.setAttribute('aria-expanded',String(open));
    launcher.setAttribute('aria-label',open?'关闭控制面板':'桌面工具');
    launcher.textContent=open?'×':'☰';
    (open?head:document.body).append(launcher);
    if(open){body.scrollTop=0;place();if(windowsOnly)windowTools?.refresh()}
    else {
      screens.replaceChildren();screens.dataset.token='';
      if(toolList){clearTimeout(toolTimeout);toolList.replaceChildren();toolList.hidden=true}
      windowTools?.cancel();controls.showMap?.()
    }
  }
  function collapse(){showMenu(false);guide.hidden=true}
  menu.attachTool=attach;
  const strip=make('div','keyStrip');
  dock.append(editor,strip);strip.hidden=false;
  const keys=control?installShortcutKeys({strip,input,enabled,shortcut}):null;
  let automatic=false;
  let savedScroll=0;
  function hideKeys(){
    controls.typing?.(false);
    keys?.reset();
    input.blur();clear();prefs?.keyboard?.(false);
    if(automatic)input.type='text';
    automatic=false;
    dock.hidden=editor.hidden=true;
    tray?.unpinTray();orientation();
    if(menu.classList.contains('editing')){
      menu.classList.remove('editing');
      shade.hidden=menu.hidden;
      body.scrollTop=savedScroll;
    }
  }
  window.addEventListener('desktopimehidden',()=>{
    if(!dock.hidden)hideKeys();
  });
  function pause(){cancelMenuHold();drag=null;tray?.cancel();collapse();hideKeys()}
  const screen=document.querySelector('main');
  function place(){
    launcher.style.left=(right?Math.max(screen.clientWidth-52,0):4)+'px';
    launcher.style.top=Math.max(0,screen.clientHeight-48)*height/100+'px';
    menu.dataset.side=right?'right':'left';
  }
  let slideMode=false,sceneRevision=null,manualScene=false,sceneButton;
  const sceneNames={video:'视频',document:'阅读',code:'代码'};
  let suggested='auto';
  function suggestScene(name){
    suggested=Object.hasOwn(sceneNames,name)?name:'auto';
    if(!manualScene && slideMode!==true){
      const previous=slideMode;
      chooseActions(suggested==='auto'?false:suggested,false);
      if(previous&&!slideMode){windowTools?.poll();tray?.poll()}
    }
  }
  // The Mac assigns a new revision when the foreground app, captured display
  // or presentation state changes. Repeated polls respect a manual choice.
  function receiveWindow(message){
    const match=/^(normal|maximized|fullscreen|slideshow|unavailable):([0-9]{1,9})$/.exec(message);
    let value=message;
    if(match){
      const revision=Number(match[2]);
      if(sceneRevision!==null && revision<sceneRevision)return;
      if(sceneRevision!==null && revision!==sceneRevision){
        manualScene=false;suggested='auto';prefs?.saveScene?.('auto');
      }
      sceneRevision=revision;
      value=match[1];
      if(!manualScene){
        const active=value==='slideshow'?true:suggested==='auto'?false:suggested;
        if(active!==slideMode||prefs?.manualSlideControls?.())prefs?.setSlideControls?.(active===true,false);
        chooseActions(active,false);
      }
      if(value==='slideshow')value='unavailable';
    }
    windowTools?.result(value);
    tray?.result(value);
  }
  let windowTools,windowModeButton,slideModeButton;
  function chooseActions(active,save=true){
    if(!control||!windowTools)return;
    if(save&&(!enabled()||document.hidden))return;
    if(save){
      manualScene=true;
      prefs?.setSlideControls?.(active===true,true);
      prefs?.saveScene?.(typeof active==='string'?active:'auto');
    }
    windowModeButton.setAttribute('aria-pressed',String(!active));
    slideModeButton.setAttribute('aria-pressed',String(active===true));
    sceneButton.textContent=sceneNames[active]||'更多';
    sceneButton.setAttribute('aria-pressed',String(typeof active==='string'));
    if(active===slideMode)return;
    slideMode=active;
    const end=()=>chooseActions(false);
    windowTools.setSlides(active,end);
    tray?.setSlides(active,end);
    if(menu.classList.contains('windowsOnly'))head.querySelector('strong').textContent=active?(sceneNames[active]||'放映控制'):'当前窗口';
    if(!active&&save){windowTools.poll();tray?.poll()}
  }
  function restoreActions(){
    if(prefs?.manualSlideControls)manualScene=prefs.manualSlideControls();
    const name=prefs?.scene?.();
    if(prefs?.slideControls)chooseActions(manualScene&&Object.hasOwn(sceneNames,name)?name:prefs.slideControls(),false);
  }
  let tray;
  if(control){
    const actions=document.createElement('div');
    actions.className='modes';actions.id='actionModes';
    actions.setAttribute('role','group');actions.setAttribute('aria-label','快捷按钮功能');
    quick.before(actions);
    windowModeButton=button(actions,'窗口控制',()=>chooseActions(false));
    slideModeButton=button(actions,'放映控制',()=>chooseActions(true));
    const extras=document.createElement('div');
    extras.className='modes';extras.id='sceneChoices';extras.hidden=true;
    actions.after(extras);
    sceneButton=button(actions,'更多',()=>{extras.hidden=!extras.hidden});
    sceneButton.id='sceneMenu';
    for(const [key,title] of Object.entries({auto:'自动',...sceneNames})){
      const item=button(extras,title,()=>{
        extras.hidden=true;
        if(key==='auto'){
          manualScene=false;prefs?.saveScene?.('auto');prefs?.setSlideControls?.(false,false);
          chooseActions(suggested==='auto'?false:suggested,false);
          windowAction?.('status');
        }else chooseActions(key);
      });
      item.id='scene-'+key;
    }
    windowModeButton.id='windowMode';slideModeButton.id='slideMode';
    windowTools=installWindowTools(quick,windowAction,shortcut,
      ()=>enabled()&&!menu.hidden&&menu.classList.contains('windowsOnly')&&!document.hidden);
    input.addEventListener('focus',()=>{if(enabled()){controls.typing?.(true);prefs?.keyboard?.(true)}});
    window.addEventListener('desktopappswipe',()=>{
      if(enabled()&&menu.hidden&&guide.hidden&&dock.hidden&&!document.hidden)shortcut(['Cmd'],'Tab');
    });
    input.addEventListener('blur',()=>controls.typing?.(false));
    quick.append(decorate(keyboard,'keyboard'));
    keyboard.onclick=()=>{
      if(!enabled())return;
      if(!dock.hidden){hideKeys();return}
      savedScroll=body.scrollTop;
      menu.classList.add('editing');
      shade.hidden=true;
      tray?.pinTray();
      dock.hidden=editor.hidden=false;input.focus();
    };
    button(strip,'收起',hideKeys).id='hideKeys';
    strip.prepend(get('hideKeys'));
    if(get('reveal'))strip.append(get('reveal'));
    const chooseMode=value=>{
      direct=Number(value==='direct');controls.setMode(value);save();refresh();
    };
    const pad=button(modes,'触摸板',()=>chooseMode('trackpad'));
    const touch=button(modes,'直接触摸',()=>chooseMode('direct'));
    const refresh=()=>{
      pad.setAttribute('aria-pressed',String(!direct&&controls.mode!=='pan'));
      touch.setAttribute('aria-pressed',String(!!direct));
    };
    if(restored)direct=Number(controls.mode==='direct');
    else controls.setMode(direct?'direct':'trackpad');
    controls.setSensitivity(speed/10);
    window.addEventListener('desktopchange',refresh);refresh();
    const toggle=button(quick,'放大镜',()=>{
      const active=controls.toggleLens();
      toggle.textContent=active?'关放大镜':'放大镜';
      toggle.setAttribute('aria-label',active?'关闭放大镜':'打开放大镜');
      toggle.setAttribute('aria-pressed',String(active));
    });
    toggle.id='magnify';
    toggle.setAttribute('aria-pressed','false');
    decorate(toggle,'lens');
    const label=document.createElement('label');
    label.innerHTML='灵敏度<input type="range" min="5" max="30" aria-label="触控板灵敏度"><output></output>';
    const range=label.querySelector('input');
    range.value=speed;
    const locate=decorate(button(session,'定位鼠标',()=>{collapse();controls.locate()}),'mouse');
    locate.id='locatePointer';
    const tuning=document.createElement('div');
    tuning.id='pointerRows';tuning.hidden=true;
    const show=button(gestures,'指针设置',()=>{
      tuning.hidden=!tuning.hidden;
      show.setAttribute('aria-expanded',String(!tuning.hidden));
      update();
    });
    show.id='pointerTuning';show.setAttribute('aria-expanded','false');
    const update=()=>{
      label.lastChild.textContent=(speed/10).toFixed(1)+'×';
      show.dataset.value=tuning.hidden?'灵敏度 '+label.lastChild.textContent+' ›':'收起';
    };
    range.oninput=()=>{speed=Number(range.value);controls.setSensitivity(speed/10);update()};
    range.onchange=save;update();
    const accel=document.createElement('label');
    accel.innerHTML='指针加速<input id="acceleration" type="range" min="0" max="20" aria-label="指针加速"><output></output>';
    const slider=accel.querySelector('input');
    slider.value=prefs?.acceleration?.()??10;
    slider.oninput=()=>{
      controls.setAcceleration?.(+slider.value/10);
      accel.lastChild.textContent=+slider.value?(slider.value/10).toFixed(1)+'×':'关闭';
    };
    slider.onchange=()=>prefs?.saveAcceleration?.(+slider.value);
    slider.oninput();tuning.append(label,accel);gestures.append(tuning);
    window.addEventListener('desktopchange',()=>{
      direct=Number(controls.mode==='direct');
      refresh();speed=Math.round(controls.sensitivity*10);
      range.value=speed;update();
    });
  }
  if(prefs?.saveMachine)window.addEventListener('desktopchange',remember);
  get('fit').hidden=false;
  quick.append(decorate(get('fit'),'fit'));
  if(pan&&control)modes.append(pan);
  decorate(button(foot,'手势帮助',()=>guide.hidden=false),'help');
  if(control&&clipboard)attach(button(session,'剪贴板同步',clipboard),'clip');
  const screens=document.createElement('div');
  let displayButton;
  screens.id='displayChoices';
  screens.style.order=1;
  if(control && requestDisplays){
    displayButton=button(media,'选择显示器',()=>{
      if(screens.hasChildNodes()){screens.replaceChildren();return}
      requestDisplays();
    });
    attach(displayButton,'display');
    media.append(screens);
  }
  details.textContent='连接详情';
  attach(details,'info');
  if(control)tray=installPadTray({controls,enabled,shortcut,windowAction,keyboard,decorate,menu,session,prefs,guide,keySettings:keys});
  if(control){chooseActions(false,false);restoreActions()}
  let toolList,toolTimeout;
  if(control&&toolsRequest){
    focusKey=decorate(button(session,'窗口聚焦',()=>{
      if(focus){stopFocus();return}
      prior=controls.snapshot();focus=true;focusKey.dataset.value='定位中';requestRect();
      focusTimer=setTimeout(()=>{if(focus){stopFocus();focusKey.dataset.value='未收到窗口位置'}},3200);
    }),'lens');
    focusKey.id='focusWindow';focusKey.dataset.value='关闭';
    toolList=document.createElement('div');
    toolList.id='windowChoices';
    const picker=decorate(button(session,'切换窗口',()=>{
      if(!toolList.hidden){toolList.replaceChildren();toolList.hidden=true;return}
      toolList.hidden=false;
      toolList.textContent='正在获取共享屏幕上的窗口…';
      if(!toolsRequest('list'))toolList.textContent='连接忙，请稍后重试';
      clearTimeout(toolTimeout);
      toolTimeout=setTimeout(()=>{toolList.textContent='未收到窗口列表，请检查 Mac 版本和辅助功能权限'},3500);
    }),'overview');
    picker.id='windowPicker';
    picker.style.order='0';toolList.style.order='0';toolList.hidden=true;
    session.append(toolList);
  }
  function toolsResult(data){
    if(data.kind==='rect'){
      if(focus&&enabled()){
        clearTimeout(focusTimer);
        if(!data.rect?.length){stopFocus();focusKey.dataset.value='无可聚焦窗口';return}
        focusKey.dataset.value='跟随中';controls.focusRect(data.rect);
      }
      return;
    }
    if(data.kind==='preview'){
      if(menu.hidden||screens.dataset.token!==data.token||!Number.isInteger(data.index)||
          !/^[A-Za-z0-9+/=]{1,24000}$/.test(data.jpeg))return;
      const b=screens.children[data.index-1];if(!b||b.querySelector('img'))return;
      const img=document.createElement('img');img.src='data:image/jpeg;base64,'+data.jpeg;
      img.alt='';b.prepend(img);return;
    }
    if(!toolList||menu.hidden||toolList.hidden||!enabled()||document.hidden)return;
    clearTimeout(toolTimeout);
    if(data.kind==='selected'){
      if(data.ok){toolList.replaceChildren();toolList.hidden=true;collapse();tray?.refresh()}
      else toolList.textContent='窗口已变化或无法激活，请重新获取列表';
      return;
    }
    if(!Array.isArray(data.items))return;
    toolList.replaceChildren();
    for(const row of data.items.slice(0,32)){
      if(!/^[a-f0-9-]{36}$/.test(row.id)||typeof row.app!=='string'||typeof row.title!=='string')continue;
      button(toolList,[row.app,row.title].filter(Boolean).join(' · ').slice(0,120),()=>{
        if(menu.hidden||!enabled()||document.hidden)return;
        toolList.textContent='正在切换…';
        toolsRequest('focus:'+row.id);
        toolTimeout=setTimeout(()=>{toolList.textContent='窗口切换未确认，请刷新列表'},3500);
      });
    }
    if(!toolList.childElementCount)toolList.textContent='当前显示器没有可切换的窗口';
    toolList.scrollIntoView({block:'nearest'});
  }
  if(control&&!clipboard){
    const notice=document.createElement('small');
    notice.textContent='当前连接暂不支持自动同步';
    body.append(notice);
  }
  if(get('stats'))body.append(get('stats'));
  exit.textContent='断开连接';
  foot.append(decorate(exit,'exit'));
  let drag,holdMenu;
  function cancelMenuHold(){clearTimeout(holdMenu);holdMenu=null}
  launcher.oncontextmenu=e=>e.preventDefault();
  launcher.onpointerdown=e=>{
    if(!e.isPrimary)return;
    launcher.setPointerCapture(e.pointerId);
    drag={x:e.clientX,y:e.clientY};
    cancelMenuHold();
    if(control&&menu.hidden&&enabled())holdMenu=setTimeout(()=>{
      if(!drag||drag.moved||!enabled()||!menu.hidden||document.hidden)return;
      drag.opened=true;
      hideKeys();guide.hidden=true;showMenu(true,true);
      prefs?.haptic?.(1);
    },480);
  };
  launcher.onpointermove=e=>{
    if(!drag||!e.isPrimary||!menu.hidden)return;
    if(!drag.moved&&Math.hypot(e.clientX-drag.x,e.clientY-drag.y)<6)return;
    cancelMenuHold();drag.moved=true;guide.hidden=true;
    launcher.style.left=e.clientX-24+'px';launcher.style.top=e.clientY-24+'px';
  };
  launcher.onpointercancel=()=>{cancelMenuHold();drag=null;place()};
  launcher.onpointerup=e=>{
    cancelMenuHold();
    if(!drag?.moved||!e.isPrimary)return;
    right=Number(e.clientX>=screen.clientWidth/2);
    height=Math.max(0,Math.min(100,Math.round((e.clientY-24)*100/Math.max(1,screen.clientHeight-48))));
    place();save();
  };
  launcher.onclick=e=>{
    if((drag?.moved||drag?.opened)&&e.detail)return;
    hideKeys();guide.hidden=true;showMenu(menu.hidden);
  };
  document.querySelector('main').addEventListener('pointerdown',()=>{guide.hidden=true},true);
  window.addEventListener('resize',place);
  new ResizeObserver(place).observe(screen);
  footer.hidden=true;
  window.desktopRestoreKeyboard=()=>{
    if(!control||!enabled()||!menu.hidden||!guide.hidden||document.hidden)return false;
    if(dock.hidden)keyboard.click();
    return document.activeElement===input;
  };
  return {
    pause,attach,hideKeys,restoreActions,toolsResult,suggestScene,
    appContext(tag){keys?.application(tag)},
    focusField(kind){
      if(!control||!enabled()||!menu.hidden||!guide.hidden||document.hidden)return false;
      if(kind==='none'){
        if(automatic&&!input.value)hideKeys();
        return false;
      }
      if(kind!=='text'&&kind!=='secure')return false;
      if(!dock.hidden&&input.value)return false;
      automatic=true;
      input.type=kind==='secure'?'password':'text';
      tray?.pinTray();
      dock.hidden=editor.hidden=false;
      input.focus({preventScroll:true});
      place();
      return document.activeElement===input;
    },
    windowResult:receiveWindow,
    curtainState(state,blocked){tray?.curtain(state,blocked)},
    refreshWindows(){restoreActions();tray?.refresh()},
    pollWindows(){
      if(!windowAction||!enabled()||document.hidden)return;
      requestRect();
      // The regular row is hidden while presenting; keep probing for exit.
      if(slideMode||(!menu.hidden&&!menu.classList.contains('windowsOnly'))||tray?.rowHidden()){
        windowAction('status');
      }else {windowTools?.poll();tray?.poll()}
    },
    displaySelected(index){
      if(displayButton)displayButton.dataset.value='显示器 '+index;
    },
    displays(count,current,choose,reason,token){
      screens.dataset.token=token||'';
      if(displayButton){
        if(count)displayButton.dataset.value='显示器 '+current;
        else delete displayButton.dataset.value;
      }
      if(!control||menu.hidden||menu.classList.contains('editing'))return;
      if(!screens.isConnected)media.append(screens);
      screens.replaceChildren();
      if(!count)screens.textContent=reason||'当前无法切换显示器';
      for(let i=1;i<=count;i++)
        button(screens,'显示器 '+i+(current===i?'（当前）':''),()=>{screens.replaceChildren();choose(i)}).disabled=current===i;
      screens.scrollIntoView({block:'nearest'});
    },
    live(){
      controls.live?.();
      tray?.live();
      launcher.hidden=false;
      header.hidden=true;
      guide.hidden=!!seen;place();
    },
    stop(){
      tray?.stop();
      controls.stop?.();
      pause();launcher.hidden=true;
      header.prepend(details);
    }
  };
};

// Receives numeric counters only. Input contents, pixels and network addresses stay out of the HUD.
window.installConnectionMeter=function(compatible){
  const prefs=window.DesktopPreferences, tools=document.getElementById('tools');
  const create=(tag,id,parent)=>{
    const node=document.createElement(tag);node.id=id;parent.append(node);return node;
  };
  const style=create('style','meterStyle',document.head);
  style.textContent=`
    #linkMeter,#linkPanel{position:fixed;z-index:3;color:#f4f7ff;background:#0a1526e8;font:13px/1.5 system-ui;
      box-shadow:0 1px 5px #0004;font-variant-numeric:tabular-nums}
    #linkMeter{border-radius:20px;padding:7px 12px;touch-action:none;user-select:none;max-width:96vw;overflow:hidden}
    #linkMeter:before{content:'●';color:var(--tone);margin-right:7px}
    #linkPanel{z-index:6;top:50%;left:50%;transform:translate(-50%,-50%);padding:18px;border-radius:17px;
      width:min(330px,94vw);max-height:90dvh;overflow:auto;background:#111e31}
    #linkPanel h2{margin:0 0 10px;font-size:17px}
    #linkPanel dl{display:grid;grid-template-columns:auto 1fr;margin:0;gap:6px 14px}
    #linkPanel dt{color:#afc0d8}#linkPanel dd{margin:0;text-align:right}
    #linkPanel p{font-size:13px;color:#bad8ff;text-align:left;padding:10px 0;margin:4px 0;line-height:1.6}
    #linkPanel button{min-height:44px;font-size:14px;margin-right:6px}
    #linkPanel[hidden],#linkMeter[hidden]{display:none!important}`;
  const badge=create('button','linkMeter',document.body), panel=create('section','linkPanel',document.body);
  panel.hidden=badge.hidden=true;
  const mode=compatible?'兼容':'低延迟';
  create('h2','linkMode',panel).textContent=compatible?'兼容连接 · VNC':'低延迟连接 · WebRTC';
  const list=create('dl','linkMetrics',panel), rows={};
  for(const [id,title] of Object.entries({delay:compatible?'输入到下次更新':'网络往返',fps:compatible?'画面更新率':'接收帧率',
    loss:'视频丢包率',quality:'画质模式',size:'分辨率',rate:'接收速率',traffic:compatible?'接收数据':'接收视频',duration:'连接时长'})){
    if(compatible&&(id==='loss'||id==='quality'))continue;
    create('dt','label-'+id,list).textContent=title;
    rows[id]=create('dd','value-'+id,list);
  }
  const hint=create('p','linkHint',panel);
  const details=create('button','linkDetails',panel);
  details.textContent=compatible?'详情与切换':'连接详情';
  details.onclick=()=>{panel.hidden=true;document.getElementById('details').click()};
  const close=create('button','linkClose',panel);
  close.textContent='收起';close.onclick=()=>panel.hidden=true;
  const toggle=create('button','linkToggle',tools);
  tools.attachTool?.(toggle,'stats');
  let [hidden,x,y]=(prefs?.meter?.()||'0,0,100').split(',').map(Number);
  let started,drag,data={},stopped=false;
  const screen=document.querySelector('main');
  function position(){
    const pad=8;
    badge.style.maxWidth=Math.max(0,screen.clientWidth-2*pad)+'px';
    badge.style.left=pad+Math.max(0,screen.clientWidth-badge.offsetWidth-2*pad)*x/100+'px';
    badge.style.top=pad+Math.max(0,screen.clientHeight-badge.offsetHeight-2*pad)*y/100+'px';
  }
  new ResizeObserver(position).observe(screen);
  const save=()=>prefs?.saveMeter?.([hidden,x,y].join(','));
  function visibility(){
    badge.hidden=!!hidden||started===undefined||stopped;
    toggle.textContent=hidden?'显示连接状态':'隐藏连接状态';
    position();
  }
  toggle.onclick=()=>{hidden=1-hidden;save();visibility()};
  badge.onpointerdown=e=>{
    if(!e.isPrimary)return;
    badge.setPointerCapture(e.pointerId);
    drag={x:e.clientX,y:e.clientY,moved:false};
  };
  badge.onpointermove=e=>{
    if(!drag||!e.isPrimary)return;
    if(!drag.moved&&Math.hypot(e.clientX-drag.x,e.clientY-drag.y)<6)return;
    drag.moved=true;
    const pct=(n,d)=>Math.max(0,Math.min(100,Math.round(100*n/Math.max(1,d))));
    x=pct(e.clientX-badge.offsetWidth/2-8,screen.clientWidth-badge.offsetWidth-16);
    y=pct(e.clientY-badge.offsetHeight/2-8,screen.clientHeight-badge.offsetHeight-16);
    position();
  };
  let moved=false;
  badge.onpointerup=e=>{if(!e.isPrimary)return;moved=!!drag?.moved;drag=null;if(moved)save()};
  badge.onpointercancel=()=>{drag=null;moved=false};
  badge.onclick=e=>{if(moved&&e.detail){moved=false;return}panel.hidden=!panel.hidden;render()};
  window.addEventListener('resize',position);
  const number=(value,unit)=>Number.isFinite(value)&&value>=0?Math.round(value)+unit:'—';
  function render(){
    if(stopped||started===undefined)return;
    const {delay,fps,size,rate,loss,traffic}=data;
    const slow=delay>=200,lossy=loss>=3;
    const elapsed=Math.floor((performance.now()-started)/1000);
    rows.delay.textContent=number(delay,' ms');
    rows.fps.textContent=number(fps,compatible?' 次/秒':' fps');
    rows.size.textContent=size||'—';
    rows.rate.textContent=number(rate,' kbps');
    if(rows.loss)rows.loss.textContent=Number.isFinite(loss)?loss.toFixed(1)+'%':'暂无有效采样';
    if(rows.quality)rows.quality.textContent=data.quality||'正在确认';
    rows.traffic.textContent=Number.isFinite(traffic)?(traffic/1048576).toFixed(1)+' MB':'—';
    rows.duration.textContent=Math.floor(elapsed/60)+' 分 '+elapsed%60+' 秒';
    badge.style.setProperty('--tone',lossy||slow?'#ff9999':compatible?'#ffcd80':'#62deb1');
    const ms=Number.isFinite(delay)?' · '+(compatible?'更新 ':'')+rows.delay.textContent:'';
    badge.textContent=mode+ms+' · '+rows.fps.textContent;
    if(!panel.hidden){
      const cause=compatible?prefs?.routeReason?.():'';
      hint.textContent=compatible?
        (cause||'兼容连接通过 Relay 转发，可能增加延迟。')+' 更新间隔从输入算到下一次画面变化，仅供参考。静止时更新率可为 0。':
        lossy?'近期视频丢包较多，可能出现卡顿。可尝试省流量模式。':
        slow?'网络往返较慢，操作可能滞后。可尝试更稳定的网络。':
        '往返时间不含画面编解码。静止画面会自动降低帧率。';
    }
    if(!drag&&!badge.hidden)position();
  }
  visibility();
  return {
    update(sample){if(stopped)return;data=sample;if(started===undefined){started=performance.now();visibility()}render()},
    pause(){panel.hidden=badge.hidden=true;drag=null},
    resume(){if(!stopped)visibility()},
    stop(){stopped=true;panel.hidden=badge.hidden=true;window.removeEventListener('resize',position)}
  };
};

function installShortcutKeys({strip,input,enabled,shortcut}){
  const modifiers=new Map();
  let repeat,last,time;
  const stop=()=>clearTimeout(repeat);
  const set=(name,state)=>{
    const mod=modifiers.get(name);
    mod.state=state;
    mod.button.setAttribute('aria-pressed',String(state>0));
    mod.button.dataset.locked=String(state===2);
  };
  function reset(){
    stop();last=null;
    for(const name of modifiers.keys())set(name,0);
  }
  function press(chord,event={}){
    if(!enabled())return;
    const parts=chord.split('+'), key=parts.pop(), flags=[];
    for(const [name,mod] of modifiers){
      if(mod.state||event[mod.field]||parts.includes(name))flags.push(name);
      if(mod.state===1)set(name,0);
    }
    last=null;
    shortcut(flags,key);
  }
  function add(label){
    const b=document.createElement('button');
    b.textContent=label;strip.append(b);
    b.onmousedown=e=>e.preventDefault();
    return b;
  }
  for(const [name,label,field] of [['Cmd','⌘','metaKey'],['Ctrl','Ctrl','ctrlKey'],['Option','Option','altKey'],['Shift','Shift','shiftKey']]){
    const b=add(label);
    b.dataset.mod=name;
    modifiers.set(name,{button:b,field,state:0});
    b.onclick=()=>{
      if(!enabled())return;
      const now=performance.now(),state=modifiers.get(name).state;
      set(name,state===1&&last===name&&now-time<400?2:state?0:1);
      last=name;time=now;
    };
  }
  const sticky=()=>Array.from(modifiers.values()).some(m=>m.state);
  const backspace=document.querySelector('[data-key="0xff08"],[data-key="Backspace"]');
  const enter=document.querySelector('[data-key="0xff0d"],[data-key="Enter"]');
  enter.type=backspace.type='button';
  strip.prepend(enter,backspace);
  enter.onmousedown=e=>e.preventDefault();
  enter.addEventListener('click',e=>{
    if(sticky()){e.stopImmediatePropagation();press('Enter')}
  },true);
  const chords={Escape:'Esc',Tab:'Tab',Left:'←',Up:'↑',Down:'↓',Right:'→',Backspace:'⌫',
    'Cmd+C':'⌘C','Cmd+X':'⌘X','Cmd+V':'⌘V','Cmd+A':'⌘A','Cmd+Z':'⌘Z','Cmd+Tab':'⌘Tab','Cmd+Space':'⌘空格','Ctrl+C':'Ctrl C'};
  let application='',appKeys=[],appRefresh;
  const parseCombos=value=>(value||'').split(',').filter(c=>/^(?:(?:Cmd|Ctrl|Option|Shift)\+){1,4}(?:[A-Z0-9]|Space|Tab|Left|Right|Up|Down)$/.test(c));
  function addCombo(chord){
    const b=add(chord.replace('Cmd','⌘').replace('Shift','⇧').replace('Option','⌥'));
    b.dataset.combo=chord;b.onclick=()=>press(chord);
  }
  const machineKeys=parseCombos(window.DesktopPreferences?.combos?.());
  function updateCombos(){
    strip.querySelectorAll('[data-combo]').forEach(b=>b.remove());
    for(const chord of new Set([...appKeys,...machineKeys]))addCombo(chord);
  }
  updateCombos();
  const saved=(window.DesktopPreferences?.shortcuts?.()||'').split(',');
  const favorites=[...new Set(saved.filter(key=>key!=='Backspace'&&Object.hasOwn(chords,key)))];
  const orderedKeys=()=>[...favorites,...Object.keys(chords).filter(key=>!favorites.includes(key))];
  for(const chord of orderedKeys()){
    const label=chords[chord];
    const b=chord==='Backspace'?backspace:add(label);
    b.dataset.chord=chord;
    b.onclick=()=>press(chord);
    if(chord==='Backspace'){
      b.onmousedown=e=>e.preventDefault();
      b.style.touchAction='none';
      b.oncontextmenu=e=>e.preventDefault();
      b.onpointerdown=e=>{
        if(!enabled())return;
        b.setPointerCapture(e.pointerId);
        const tick=()=>{press(chord);repeat=setTimeout(tick,75)};
        stop();press(chord);repeat=setTimeout(tick,450);
      };
      b.onlostpointercapture=b.onpointercancel=b.onpointerup=stop;
      b.onclick=e=>{if(!e.detail)press(chord)};
    }
  }
  const letter=v=>/^[a-z0-9 ]$/i.test(v)?v===' '?'Space':v.toUpperCase():null;
  // Android IMEs may only supply beforeinput (keydown Unidentified).
  input.addEventListener('beforeinput',e=>{
    if(!e.isComposing&&e.cancelable&&sticky()&&e.data&&letter(e.data)){
      e.preventDefault();press(letter(e.data));
    }
  },true);
  window.addEventListener('keydown',e=>{
    // noVNC owns physical keyboard events targeted at its canvas.
    if(!enabled()||e.isComposing||e.keyCode===229||e.target.tagName==='CANVAS'||e.target.type==='range')return;
    const modified=sticky()||e.metaKey||e.ctrlKey||e.altKey;
    if(e.target===input&&!modified&&!['Escape','Tab'].includes(e.key))return;
    const name=e.key.replace(/^Arrow/,'');
    const key=letter(e.key)||(/^(Enter|Tab|Escape|Backspace|Delete|Left|Up|Right|Down|Home|End|PageUp|PageDown)$/.test(name)?name:null);
    if(!key)return;
    e.preventDefault();e.stopImmediatePropagation();
    if(!e.repeat||key==='Backspace')press(key,e);
  },true);
  window.addEventListener('blur',reset);
  document.addEventListener('visibilitychange',reset);
  input.addEventListener('blur',reset);
  return {reset,application(tag){
    const target=/^[0-9a-f]{24}$/.test(tag)?tag:'';
    if(application===target)return;
    application=target;
    appKeys=target?parseCombos(window.DesktopPreferences?.appCombos?.(target)):[];
    updateCombos();appRefresh?.();
  },configure(parent){
    const title=document.createElement('small');title.textContent='组合键 · 仅当前机器（最多 6 个）';parent.append(title);
    const scope=document.createElement('button');
    scope.id='keyScope';parent.append(scope);
    let scoped=false,custom=machineKeys;
    scope.onclick=()=>{scoped=!scoped;render()};
    const combo=document.createElement('div');combo.id='customKeys';parent.append(combo);
    const mods=['Cmd','Ctrl','Option','Shift'].map(name=>{
      const mod=add(name);combo.append(mod);mod.setAttribute('aria-pressed','false');
      mod.onclick=()=>mod.setAttribute('aria-pressed',String(mod.getAttribute('aria-pressed')!=='true'));return mod;
    });
    const pick=document.createElement('select');pick.setAttribute('aria-label','组合键主键');
    for(const k of [...'ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789','Tab','Space','Left','Right','Up','Down'])pick.add(new Option(k,k));
    combo.append(pick);
    const save=add('添加');combo.append(save);
    const list=document.createElement('div');list.className='keyChoices';parent.append(list);
    function persist(){
      if(scoped)window.DesktopPreferences?.saveAppCombos?.(application,custom.join(','));
      else window.DesktopPreferences?.saveCombos?.(custom.join(','));
      updateCombos();
    }
    function render(){
      scope.hidden=!application;
      custom=scoped?appKeys:machineKeys;
      title.textContent=scoped?'组合键 · 当前应用（最多 6 个）':'组合键 · 当前机器（最多 6 个）';
      scope.textContent=scoped?'改为整台机器':'改为当前应用';
      list.replaceChildren();
      for(const c of custom){
        const remove=document.createElement('button');remove.textContent=c+' ×';remove.style.overflowWrap='anywhere';
        remove.onclick=()=>{custom.splice(custom.indexOf(c),1);strip.querySelector('[data-combo="'+c+'"]')?.remove();persist();render()};
        list.append(remove);
      }
      save.disabled=custom.length>=6;
    }
    save.onclick=()=>{
      const parts=mods.filter(m=>m.getAttribute('aria-pressed')==='true').map(m=>m.textContent);
      if(!parts.length){title.textContent='请先选择修饰键';return}
      const c=[...parts,pick.value].join('+');
      if(custom.includes(c)||Object.hasOwn(chords,c)){title.textContent='该快捷键已存在';return}
      if(custom.length<6){custom.push(c);persist();render();title.textContent='已添加到键盘快捷栏'}
    };
    appRefresh=()=>{scoped=false;render()};render();
    const caption=document.createElement('small');caption.textContent='置顶键盘快捷键';parent.append(caption);
    const choices=document.createElement('div');choices.className='keyChoices';parent.append(choices);
    for(const [name,label] of Object.entries(chords)){
      if(name==='Backspace')continue;
      const b=document.createElement('button');b.textContent=label;
      b.setAttribute('aria-pressed',String(favorites.includes(name)));
      b.onclick=()=>{
        const i=favorites.indexOf(name);
        if(i>=0)favorites.splice(i,1);else favorites.push(name);
        b.setAttribute('aria-pressed',String(i<0));
        window.DesktopPreferences?.saveShortcuts?.(favorites.join(','));
        for(const key of orderedKeys())
          if(key!=='Backspace')strip.append(strip.querySelector('[data-chord="'+key+'"]'));
      };
      choices.append(b);
    }
  }};
}
