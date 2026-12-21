"""Offline gesture and keyboard regression checks shared by both transports."""
from pathlib import Path

from playwright.sync_api import sync_playwright

controls = Path(__file__).resolve().parents[1] / 'app/src/main/assets/vnc/controls.js'

with sync_playwright() as playwright:
    browser = playwright.chromium.launch(channel="chrome")
    page = browser.new_page(device_scale_factor=3)
    page.set_content("""
        <style>body{margin:0;display:flex;flex-direction:column;width:400px;height:300px}main{position:relative}
        #desktopStage{flex-direction:column!important}#trackpad{flex-basis:50%!important}
        header,footer{display:none}#controlZone.direct,#keyDock{position:absolute!important}</style>
        <main></main><header></header><footer></footer>
        <form><input><button data-key="Enter"></button><button data-key="Backspace"></button></form>
        <button id="fit"></button><button id="keyboard"></button>
        <button id="details"></button><button id="exit"></button>
    """)
    page.add_script_tag(path=str(controls))
    page.evaluate("""()=>{
        const root=document.querySelector('main'),enabled=()=>true;
        window.events=[];window.feedback=[];window.writes=[];
        window.DesktopPreferences={load:()=>'1,1,62,0,10',save(){},
            tray:()=>'ksop:1111:00',
            loadMachine:()=>'free,1500000,direct',saveMachine:v=>writes.push(v),
            haptic:k=>feedback.push(k)};
        const source=document.createElement('canvas');
        source.width=800;source.height=600;
        window.c=installDesktopControls({root,source,enabled,control:true,size:()=>[800,600],
            render:(...args)=>window.view=args,send:m=>events.push(m)});
        installDesktopToolbar({controls:c,enabled,control:true,clear(){},shortcut(){},
            editor:document.querySelector('form'),exit:document.getElementById('exit')}).live();
        window.touch=(kind,x,x2)=>{
            const surface=c.mode==='trackpad'?document.querySelector('#trackpad'):root;
            const box=surface.getBoundingClientRect();
            const changedTouches=[x,x2].filter(v=>v!==undefined).map((clientX,identifier)=>
                new Touch({target:surface,identifier,clientX,clientY:box.top+box.height/2}));
            surface.dispatchEvent(new TouchEvent('touch'+kind,{changedTouches,bubbles:true,cancelable:true}));
        };
    }""")
    page.wait_for_function("view[2]===.75 && c.mode==='direct'")
    page.evaluate("touch('start',300);touch('end',300)")
    page.wait_for_function("feedback.join()==='0'")
    base = page.evaluate("c.snapshot()")
    page.evaluate("document.querySelector('#keyboard').click()")
    assert page.evaluate("view[2]===1 && Math.abs(view[0]+c.pointer.x*800-200)<.001")
    assert page.evaluate("c.snapshot()") == base
    page.evaluate("document.querySelector('#hideKeys').click()")
    assert page.evaluate("view[2]===.75 && !writes.length")
    assert page.evaluate("c.snapshot()") == base
    page.evaluate("c.click('right');touch('start',320)")
    page.wait_for_function("feedback.join()==='0,1,2'")
    page.evaluate("touch('move',395)")
    page.wait_for_function("view[0]<-110")
    page.evaluate("touch('end',395)")
    released = page.evaluate("events.length")
    page.wait_for_timeout(100)
    assert page.evaluate("events.length") == released
    assert page.evaluate("feedback.at(-1)===3 && events.at(-1).kind==='up'")
    page.evaluate("""c.setMode('trackpad');c.setGeometry('fit');
        touch('start',150,250);touch('move',120,280);touch('move',100,300);touch('end',100,300)""")
    assert page.evaluate("writes.slice(-2)") == ['fit,1000000,trackpad', 'free,2000000,trackpad']
    slow, fast = page.evaluate("""()=>{
        const centered=c.snapshot();centered[4]=500000;c.restore(centered);
        let now=0;
        performance.now=()=>now;
        return [200,10].map(ms=>{
            const before=c.pointer.x;
            touch('start',100);now+=ms;touch('move',120);touch('end',120);
            return (c.pointer.x-before)*800*view[2];
        });
    }""")
    assert 0 < slow < 10 and 40 < fast < 60, (slow, fast)
    page.evaluate("""()=>{
        document.body.style.height='480px';
        c.setMode('direct');c.setGeometry('fit');
        const draw=CanvasRenderingContext2D.prototype.drawImage;
        CanvasRenderingContext2D.prototype.drawImage=function(...args){
            if(this.canvas.id==='lens')window.sampleWidth=args[3];
            return draw.apply(this,args);
        };
        c.toggleLens()
    }""")
    assert page.evaluate("lens.width===3*lens.clientWidth && lens.clientWidth>=160 && sampleWidth<=lens.clientWidth/1.5")
    page.evaluate("c.toggleLens()")
    assert page.evaluate("lens.hidden && !lens.width")
    browser.close()
    print('Desktop gestures, haptics, machine settings and IME viewport passed')
