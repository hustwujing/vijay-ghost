'use strict';
// Coordinates stay normalized across frame-size and viewport changes. The
// adapter sizes the actual surface so physical mouse hit-testing stays native.
window.installDesktopControls=function({root,size,render,enabled,control,send,onReset}){
  const clamp=(v,min,max)=>Math.max(min,Math.min(max,v));
  const cursor=document.createElement('div');
  cursor.style.cssText='position:absolute;z-index:1;pointer-events:none;border-radius:50%;width:18px;height:18px;border:2px solid white;background:#38cba7aa;box-shadow:0 0 0 1px black;transform:translate(-50%,-50%)';
  cursor.hidden=true;
  root.append(cursor);
  root.style.touchAction='none';
  let x=.5,y=.5,cx=.5,cy=.5,mode='trackpad',geometry='fit',sensitivity=1;
  let w,h,W,H,left,top,scale,minimum,zoom=1;
  const changed=()=>window.dispatchEvent(new Event('desktopchange'));
  function layout(){
    [w,h]=size();
    W=root.clientWidth; H=root.clientHeight;
    if(!w||!h||!W||!H)return;
    minimum=Math.min(W/w,H/h);
    scale=geometry==='original'?1:minimum*zoom;
    const offset=(view,span,center)=>span<=view?(view-span)/2:clamp(view/2-center*span,view-span,0);
    left=offset(W,w*scale,cx);
    top=offset(H,h*scale,cy);
    cx=(W/2-left)/(w*scale);
    cy=(H/2-top)/(h*scale);
    render(left,top,scale,geometry);
    position();
  }
  function position(){
    cursor.style.left=left+x*w*scale+'px';
    cursor.style.top=top+y*h*scale+'px';
  }
  function emit(kind){
    if(control && enabled())send({kind,x,y});
  }
  function move(nx,ny,kind){
    x=clamp(nx,0,1); y=clamp(ny,0,1);
    cursor.hidden=false;
    const px=left+x*w*scale,py=top+y*h*scale;
    const dx=px-clamp(px,Math.min(36,W/3),W-Math.min(36,W/3));
    const dy=py-clamp(py,Math.min(36,H/3),H-Math.min(36,H/3));
    if(mode==='trackpad'&&(dx||dy)){
      cx+=dx/(w*scale); cy+=dy/(h*scale);
      layout();
    }else position();
    if(kind)emit(kind);
  }
  const fingers=new Map(), moved=new Set();
  let state,origin,last,timer,tapTimer,pending=false,started;
  function flushTap(){
    clearTimeout(tapTimer);
    if(pending)emit('click');
    pending=false;
  }
  function reset(){
    clearTimeout(timer);
    clearTimeout(tapTimer);
    pending=false;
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
    if(!control||mode==='pan')return;
    if(mode==='direct'){
      const nx=(origin.x-left)/(w*scale),ny=(origin.y-top)/(h*scale);
      if(nx<0||nx>1||ny<0||ny>1){state='outside';return}
      if(Math.hypot((nx-x)*w*scale,(ny-y)*h*scale)>20)flushTap();
      move(nx,ny);
    }
    timer=setTimeout(()=>{
      if(state!=='tap'||!enabled())return;
      flushTap();
      state='drag';
      navigator.vibrate?.(25);
      move(x,y,'down');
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
      else if(!control||mode==='pan')state='pan';
      else state=state==='pair'?'scroll':'move';
    }
    if(state==='zoom'){
      const anchorX=(last.x-left)/(w*scale),anchorY=(last.y-top)/(h*scale);
      zoom=clamp(scale/ minimum*p.d/Math.max(last.d,1),1,Math.max(8,2/minimum));
      cx=anchorX+(W/2-p.x)/(w*minimum*zoom);
      cy=anchorY+(H/2-p.y)/(h*minimum*zoom);
      geometry=zoom===1?'fit':'free';
      layout();
      changed();
    }else if(state==='scroll'){
      send({kind:'scroll',x:Math.round(dx*2),y:Math.round(dy*2)});
    }else if(state==='pan'){
      cx-=dx/(w*scale); cy-=dy/(h*scale);
      layout();
    }else{
      const speed=Math.hypot(dx,dy)/Math.max(8,p.time-last.time);
      const gain=sensitivity*(.65+1.5*speed/(speed+1));
      if(mode==='direct')move((p.x-left)/(w*scale),(p.y-top)/(h*scale),state);
      else move(x+dx*gain/(w*scale),y+dy*gain/(h*scale),state);
    }
    last=p;
  }
  function finish(){
    clearTimeout(timer);
    if(state==='drag')emit('up');
    else if(state==='pair'&&timer){state='ignore';return}
    else if(control&&mode!=='pan'&&performance.now()-started<500){
      if(state==='pair')emit('right');
      if(state==='tap'){
        move(x,y);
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
    e.preventDefault();
    e.stopImmediatePropagation();
    if(e.type==='touchcancel'||!enabled()||!w||!h){reset();return}
    const box=root.getBoundingClientRect();
    let dirty=false;
    for(const t of e.changedTouches){
      const id=t.identifier;
      if(e.type==='touchend'){
        if(fingers.delete(id)&&state!=='ignore')finish();
      }else if(e.type==='touchstart'||fingers.has(id)){
        if(e.type==='touchmove')moved.add(id);
        fingers.set(id,{x:t.clientX-box.left,y:t.clientY-box.top});
        dirty=true;
      }
    }
    if(!dirty)return;
    // A contact predating pause must not turn its new partner into a tap.
    if(e.touches.length>fingers.size){reset();return}
    if(e.type==='touchstart'){
      if(fingers.size>2||state==='drag'){reset();return}
      if(!state||fingers.size===1||state==='tap'||state==='move'||state==='outside'||e.changedTouches.length===2)begin();
    }else if(state&&state!=='ignore'&&state!=='outside')motion();
  }
  for(const type of ['touchstart','touchmove','touchend','touchcancel'])
    root.addEventListener(type,touch,{capture:true,passive:false});
  root.addEventListener('pointerdown',e=>{if(e.pointerType==='mouse'){reset();cursor.hidden=true}},true);
  root.addEventListener('contextmenu',e=>e.preventDefault());
  window.addEventListener('blur',reset);
  document.addEventListener('visibilitychange',reset);
  new ResizeObserver(()=>{reset();layout()}).observe(root);
  layout();
  return window.desktopControls={
    reset,layout,get active(){return !!fingers.size},get mode(){return mode},
    get geometry(){return geometry},get sensitivity(){return sensitivity},
    setMode(value){
      if(!['trackpad','direct','pan'].includes(value))return;
      reset();mode=value;changed();
    },
    setSensitivity(value){
      if(Number.isFinite(value)){sensitivity=clamp(value,.5,3);changed()}
    },
    setGeometry(value){
      if(!['original','fit'].includes(value))return;
      reset();geometry=value;zoom=1;layout();changed();
    },
    click(kind){
      if(control&&enabled()&&['click','right','double'].includes(kind)){reset();move(x,y,kind)}
    }
  };
};
