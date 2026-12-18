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
  let w,h,W,H,left,top,scale,minimum,zoom=1;
  const changed=()=>window.dispatchEvent(new Event('desktopchange'));
  const lens=document.createElement('canvas');
  lens.id='lens';
  lens.hidden=true;
  lens.width=0;
  lens.style.cssText='position:absolute;z-index:2;pointer-events:none;border-radius:50%;outline:2px solid white;box-shadow:0 3px 12px #0009;background:#122034';
  let magnify=false,frame;
  function clearLens(){
    cancelAnimationFrame(frame);
    frame=null;
    lens.hidden=true;
    if(lens.width)lens.width=0;
  }
  function drawLens(){
    const px=left+x*w*scale,py=top+y*h*scale;
    const d=Math.floor(Math.min(132,W-8,(H-48)/2));
    if(!magnify||cursor.hidden||document.hidden||!enabled()||!scale||d<24||
       px<0||px>W||py<0||py>H||source.readyState<2)return clearLens();
    if(lens.width!==d)lens.width=lens.height=d;
    const ctx=lens.getContext('2d');
    ctx.clearRect(0,0,d,d);
    const span=d/(scale*2);
    ctx.drawImage(source,x*w-span/2,y*h-span/2,span,span,0,0,d,d);
    lens.style.left=clamp(px-d/2,4,W-d-4)+'px';
    lens.style.top=(py>=H/2?py-d-20:py+20)+'px';
    lens.hidden=false;
    frame=requestAnimationFrame(drawLens);
  }
  function layout(){
    clearLens();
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
    if(magnify&&frame==null)drawLens();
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
    clearLens();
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
      zoom=clamp(scale/ minimum*p.d/Math.max(last.d,1),1,Math.min(64,Math.max(8,2/minimum)));
      cx=anchorX+(W/2-p.x)/(w*minimum*zoom);
      cy=anchorY+(H/2-p.y)/(h*minimum*zoom);
      onReset?.();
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
      if(!state||fingers.size===1||state==='tap'||state==='move'||state==='pan'||state==='outside'||e.changedTouches.length===2)begin();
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
    snapshot(){
      return [geometry,...[zoom,cx,cy,x,y].map(v=>Math.round(v*1e6)),mode,Math.round(sensitivity*10)];
    },
    restore(value){
      if(!Array.isArray(value)||value.length!==8)return false;
      const [view,z,u,v,a,b,input,speed]=value;
      if(!['fit','original','free'].includes(view)||!['trackpad','direct','pan'].includes(input)||
         ![z,u,v,a,b,speed].every(Number.isInteger)||z<1e6||z>64e6||(view!=='free'&&z!==1e6)||
         [u,v,a,b].some(n=>n<0||n>1e6)||speed<5||speed>30)return false;
      reset();
      geometry=view;zoom=z/1e6;cx=u/1e6;cy=v/1e6;x=a/1e6;y=b/1e6;
      mode=input;sensitivity=speed/10;
      cursor.hidden=!control;
      layout();changed();
      return true;
    },
    toggleLens(){
      magnify=!magnify;
      if(magnify){
        root.append(lens);
        cursor.hidden=false;
        position();
      }else clearLens();
      return magnify;
    },
    get pointer(){return {x,y}},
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

// Both embedded transports keep their own IME editor and packet encoding.
window.installDesktopToolbar=function({controls,control,enabled,editor,shortcut,clear,exit,pan,clipboard,requestDisplays}){
  const get=id=>document.getElementById(id);
  const header=document.querySelector('header'), footer=document.querySelector('footer');
  const input=editor.querySelector('input');
  let [seen,right,height,direct,speed]=(window.DesktopPreferences?.load()||'0,1,62,0,10').split(',').map(Number);
  const save=()=>window.DesktopPreferences?.save([seen,right,height,direct,speed].join(','));
  const style=document.createElement('style');
  style.textContent=`
    #launcher,#tools,#guide,#keyDock{position:fixed;z-index:5;background:#122034f7;color:#edf5ff;
      border:1px solid #475b73;box-shadow:0 3px 16px #0006}
    #launcher{height:48px;width:48px;padding:0;border-radius:50%;touch-action:none;font-size:23px;color:#91e2cc}
    #tools,#guide{width:min(310px,96vw);padding:12px;border-radius:18px;max-height:94dvh;overflow:auto}
    #tools{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:6px}
    #tools button,#keyDock button{min-width:48px;padding:9px;min-height:48px}
    #tools #details{margin:0}
    #tools #exit,#tools #end{grid-column:1/-1}
    #tools label,#tools small{grid-column:1/-1;display:flex;align-items:center;gap:10px;margin:5px}
    #tools input{min-width:0;width:0;flex:1;padding:0;outline:none;accent-color:#8bdfcb}
    #guide{top:50%;left:50%;transform:translate(-50%,-50%);line-height:1.75;padding:18px}
    #guide b{display:block;color:#94e9d3;font-size:17px;margin-bottom:6px}
    #dismiss{display:block;width:100%;margin-top:12px;background:#98dfd0;color:#102339}
    #keyDock{position:relative;flex:none;max-height:75dvh;overflow:auto}
    #keyDock form,#keyDock #typing{padding:4px;gap:4px}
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
    '单指滑动移光标，轻点点击，长按拖动。<br>双指轻点右键，上下滑动滚动，捏合缩放。<br>点 ☰ 切换触控模式，拖动 ☰ 换边。<br>修饰键轻点一次生效，双击锁定，再点解锁。':
    '当前仅查看。单指平移，双指捏合缩放。点 ☰ 切换画面大小，拖动 ☰ 可换边。')+
    '<button id="dismiss">知道了</button>';
  get('dismiss').onclick=()=>{seen=1;save();guide.hidden=true};
  const details=get('details'),keyboard=get('keyboard');
  const button=(parent,title,action)=>{
    const b=document.createElement('button');
    b.textContent=title;b.onclick=action;parent.append(b);return b;
  };
  function collapse(){menu.hidden=guide.hidden=true}
  const strip=make('div','keyStrip');
  dock.append(editor,strip);strip.hidden=false;
  const keys=control?installShortcutKeys({strip,input,enabled,shortcut}):null;
  function hideKeys(){
    keys?.reset();
    input.blur();clear();
    dock.hidden=editor.hidden=true;
  }
  function pause(){collapse();hideKeys()}
  function place(){
    launcher.style.left=(right?Math.max(innerWidth-52,0):4)+'px';
    launcher.style.top=Math.max(0,innerHeight-dock.offsetHeight-48)*height/100+'px';
    menu.style[right?'right':'left']=innerWidth>=370?'54px':'2vw';
    menu.style[right?'left':'right']='auto';
    menu.style.top=Math.max(0,Math.min(innerHeight-menu.offsetHeight-4,launcher.offsetTop-menu.offsetHeight/2))+'px';
  }
  let label;
  if(control){
    menu.append(keyboard);
    keyboard.onclick=()=>{
      if(!enabled())return;
      collapse();dock.hidden=editor.hidden=false;input.focus();
    };
    button(strip,'收起',hideKeys).id='hideKeys';
    strip.prepend(get('hideKeys'));
    const mode=button(menu,'',()=>{
      direct=1-direct;controls.setMode(direct?'direct':'trackpad');save();
    });
    const refresh=()=>mode.textContent=controls.mode==='direct'?'切换触控板':'切换直接触摸';
    controls.setMode(direct?'direct':'trackpad');
    controls.setSensitivity(speed/10);
    window.addEventListener('desktopchange',refresh);refresh();
    const toggle=button(menu,'放大镜 · 关',()=>{
      const active=controls.toggleLens();
      toggle.textContent=active?'放大镜 · 开':'放大镜 · 关';
      toggle.setAttribute('aria-pressed',String(active));
      collapse();
    });
    toggle.id='magnify';
    toggle.setAttribute('aria-pressed','false');
    button(menu,'右键',()=>controls.click('right'));
    label=document.createElement('label');
    label.innerHTML='灵敏度<input type="range" min="5" max="30" aria-label="触控板灵敏度"><output></output>';
    const range=label.querySelector('input');
    range.value=speed;
    const update=()=>label.lastChild.textContent=(speed/10).toFixed(1)+'×';
    range.oninput=()=>{speed=Number(range.value);controls.setSensitivity(speed/10);update()};
    range.onchange=save;update();
    window.addEventListener('desktopchange',()=>{
      direct=Number(controls.mode==='direct');
      speed=Math.round(controls.sensitivity*10);
      range.value=speed;update();
    });
  }
  menu.append(get('fit'));
  if(label)menu.append(label);
  if(pan&&control)menu.append(pan);
  button(menu,'手势帮助',()=>guide.hidden=false);
  if(control){
    if(clipboard)button(menu,'剪贴板同步',clipboard);
    else {
      const notice=document.createElement('small');
      notice.textContent='当前连接暂不支持自动同步';
      menu.append(notice);
    }
  }
  const screens=document.createElement('div');
  if(control && requestDisplays)button(menu,'选择显示器',requestDisplays);
  if(control)menu.append(screens);
  menu.append(details,exit);
  if(get('stats'))menu.append(get('stats'));
  menu.onclick=e=>{
    if(e.target.closest('button'))menu.hidden=true;
  };
  let drag;
  launcher.onpointerdown=e=>{
    if(!e.isPrimary)return;
    launcher.setPointerCapture(e.pointerId);
    drag={x:e.clientX,y:e.clientY};
  };
  launcher.onpointermove=e=>{
    if(!drag||!e.isPrimary)return;
    if(!drag.moved&&Math.hypot(e.clientX-drag.x,e.clientY-drag.y)<6)return;
    drag.moved=true;collapse();
    launcher.style.left=e.clientX-24+'px';launcher.style.top=e.clientY-24+'px';
  };
  launcher.onpointercancel=()=>{drag=null;place()};
  launcher.onpointerup=e=>{
    if(!drag?.moved||!e.isPrimary)return;
    right=Number(e.clientX>=innerWidth/2);
    height=Math.max(0,Math.min(100,Math.round((e.clientY-24)*100/Math.max(1,innerHeight-dock.offsetHeight-48))));
    place();save();
  };
  launcher.onclick=e=>{
    if(drag?.moved&&e.detail)return;
    hideKeys();guide.hidden=true;menu.hidden=!menu.hidden;place();
  };
  document.querySelector('main').addEventListener('pointerdown',collapse,true);
  window.addEventListener('resize',place);
  new ResizeObserver(place).observe(dock);
  footer.hidden=true;
  return {
    pause,
    displays(count,current,choose){
      if(!control)return;
      screens.replaceChildren();
      if(!count)screens.textContent='当前无法切换显示器';
      for(let i=1;i<=count;i++)
        button(screens,'显示器 '+i+(current===i?'（当前）':''),()=>{screens.replaceChildren();choose(i)}).disabled=current===i;
      menu.hidden=false;place();
    },
    live(){
      launcher.hidden=false;
      header.hidden=true;
      guide.hidden=!!seen;place();
    },
    stop(){
      pause();launcher.hidden=true;
      header.prepend(details);
    }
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
  enter.onmousedown=e=>e.preventDefault();
  enter.addEventListener('click',e=>{
    if(sticky()){e.stopImmediatePropagation();press('Enter')}
  },true);
  const chords={Escape:'Esc',Tab:'Tab',Left:'←',Up:'↑',Down:'↓',Right:'→',Backspace:'⌫',
    'Cmd+C':'⌘C','Cmd+V':'⌘V','Cmd+A':'⌘A','Cmd+Z':'⌘Z','Cmd+Tab':'⌘Tab','Cmd+Space':'⌘空格','Ctrl+C':'Ctrl C'};
  for(const [chord,label] of Object.entries(chords)){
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
  return {reset};
}
