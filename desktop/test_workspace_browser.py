"""Workspace controls with synthetic video dimensions, input, and preferences."""
from pathlib import Path
from playwright.sync_api import sync_playwright

assets=Path(__file__).resolve().parents[1]/"app/src/main/assets"
html=(assets/"desktop/index.html").read_text().replace("/*__CONTROLS__*/",(assets/"vnc/controls.js").read_text()).replace("__CONFIG__", '{"control":true,"embedded":true}')
with sync_playwright() as pw:
    browser=pw.chromium.launch(channel='chrome')
    page=browser.new_page(viewport=dict(width=390,height=844),has_touch=True)
    errors=[]
    page.on("pageerror",lambda e:errors.append(str(e)))
    page.set_default_timeout(4000)
    page.set_content("""<script>
    window.sent=[];window.memory={};window.appKeys={};
    window.DesktopPreferences={
        load:()=>'1,1,62,0,10',save(){},saveMachine(){},centerFor:()=> '500000,500000',
        geometryFor:w=>w?'free,2000000,trackpad':'fit,1000000,trackpad',
        padSize:w=>memory[w]||0, savePadSize:(w,n)=>memory[w]=n,
        saveAppCombos:(key,value)=>appKeys[key]=value, appCombos:key=>appKeys[key]||''
    };
    window.RTCPeerConnection=class {setRemoteDescription(){return new Promise(()=>{})} async getStats(){return []}};
    </script>"""+html)
    page.evaluate("""()=>{
        Object.defineProperties(video,{videoWidth:{value:1920},videoHeight:{value:1080}});
        pc.ondatachannel({channel:{readyState:'open',bufferedAmount:0,send:v=>sent.push(v)}});
        paused=false;reported=true;toolbar.live();desktopControls.layout();
        window.tools=value=>channel.onmessage({data:'tools:'+JSON.stringify(value)});
    }""")
    page.locator('#launcher').click()
    page.locator('#focusWindow').click()
    assert page.evaluate("sent.includes('tools:rect')")
    page.evaluate("tools({kind:'rect',rect:[2500,2500,4000,4000]})")
    assert page.evaluate('desktopControls.snapshot()[1]')>1000000
    page.wait_for_function("sent.some(s=>s.startsWith('region:')&&s.length>8)")
    page.wait_for_function("sent.includes('quality:text')")
    page.locator('#focusWindow').click()
    assert page.evaluate('desktopControls.geometry')=='fit'
    page.evaluate("""()=>{
        toolbar.displays(2,1,()=>{},null,'sample');
        tools({kind:'preview',index:2,token:'old',jpeg:'AA=='});
        toolbar.appContext('a'.repeat(24))
    }""")
    assert page.locator('#displayChoices img').count()==0
    page.evaluate("tools({kind:'preview',index:2,token:'sample',jpeg:'AA=='})")
    assert page.locator('#displayChoices img').count()==1
    page.locator('#traySetup').click()
    page.locator('#keyScope').click()
    page.locator('#customKeys button').first.click()
    page.locator('#customKeys select').select_option('S')
    page.locator('#customKeys button').last.click()
    assert page.evaluate("appKeys['a'.repeat(24)]")=='Cmd+S'
    page.evaluate("toolbar.appContext('b'.repeat(24))")
    assert page.locator('[data-combo]').count()==0
    page.locator('#launcher').click()
    assert page.locator('#displayChoices img').count()==0
    grip=page.locator('#padResize').bounding_box()
    page.mouse.move(grip['x']+40,grip['y']+10)
    page.mouse.down()
    page.mouse.move(grip['x']+40,grip['y']+65)
    page.mouse.up()
    assert page.evaluate("memory.false>33 && memory.false<53"),page.evaluate("memory")
    page.set_viewport_size(dict(width=844,height=390))
    page.wait_for_function("desktopControls.snapshot()[1]===2000000")
    page.set_viewport_size(dict(width=390,height=844))
    page.wait_for_function("desktopControls.snapshot()[1]===1000000")
    assert not errors,errors
    browser.close()
    print('Focus, region hints, preview lifetime, shortcut scoping, layout and rotation passed')
