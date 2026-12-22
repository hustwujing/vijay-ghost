"""Real toolbar, synthetic screen and channel. Exercise short viewports without remote input."""
from pathlib import Path
from playwright.sync_api import sync_playwright

assets = Path(__file__).resolve().parents[1] / 'app/src/main/assets'
html = (assets/'desktop/index.html').read_text().replace(
    '/*__CONTROLS__*/', (assets/'vnc/controls.js').read_text()
).replace('__CONFIG__', '{"control":true,"embedded":true}')

with sync_playwright() as pw:
    browser = pw.chromium.launch(channel='chrome')
    page = browser.new_page()
    errors = []
    page.on('pageerror', lambda e: errors.append(str(e)))
    page.set_content("""<script>
        window.DesktopPreferences={load:()=>'1,1,62,0,10',save(){}};
        window.RTCPeerConnection=class {setRemoteDescription(){return new Promise(()=>{})} async getStats(){return []}};
    </script>""" + html)
    page.evaluate("""()=>{
        video.hidden=statusText.hidden=true;
        window.sent=[];
        pc.ondatachannel({channel:{readyState:'open',bufferedAmount:0,send:m=>sent.push(m)}});
        reported=true;paused=false;toolbar.live();clearInterval(timer);
        toolbar.attach(soundButton,'audio');
        soundButton.dataset.value='等待 Mac 授权 · 取消';
        channel.onmessage({data:'curtain:off:unauthorized'});
        document.getElementById('launcher').click();
    }""")
    for width,height in [(280,540),(320,568),(360,640),(372,798),(390,844),(430,932),
                         (568,320),(640,360),(798,372),(844,180),(960,540),(768,1024)]:
        page.set_viewport_size(dict(width=width,height=height))
        for large in [False,True]:
            page.evaluate("""large=>{
                document.getElementById('tools').style.fontSize=large?'19px':'14px'
            }""",large)
            issues = page.evaluate("""()=>{
                const panel=document.getElementById('tools'), r=panel.getBoundingClientRect();
                const out=[];
                if(r.left<0||r.top<0||r.right>innerWidth+1||r.bottom>innerHeight+1)out.push('panel');
                for(const b of panel.querySelectorAll('button,input')){
                    if(!b.offsetWidth)continue;
                    b.scrollIntoView({block:'nearest'});
                    const box=b.getBoundingClientRect();
                    const visible=document.elementFromPoint(box.x+box.width/2,box.y+box.height/2);
                    if(!b.contains(visible)||b.scrollWidth>b.clientWidth+1||box.width<40||box.height<39)
                        out.push([b.id,b.textContent,b.scrollWidth,b.clientWidth,visible?.id]);
                }
                return out;
            }""")
            assert not issues, (width,height,large,issues)
    page.set_viewport_size(dict(width=372,height=798))
    page.evaluate("channel.onmessage({data:'window:normal'});sent.length=0")
    assert page.locator('#tools .windowBox').is_hidden()
    assert page.locator('#tools #keyboard,#tools #magnify,#tools #fit').count()==0
    page.locator('#launcher').click()
    page.locator('#launcher').click(delay=600)
    page.evaluate("channel.onmessage({data:'window:normal'});sent.length=0")
    green=page.locator('#windowMax')
    green.click(delay=850)
    assert page.evaluate("sent.filter(m=>m.startsWith('window:'))")==['window:armFull','window:fullscreen']
    assert '正在进入全屏' in page.locator('#tools .windowCaption').inner_text()
    page.evaluate("channel.onmessage({data:'window:fullscreen'});sent.length=0")
    green.click(delay=850)
    assert page.evaluate("sent.filter(m=>m.startsWith('window:'))")==['window:armFull','window:fullscreen']
    page.evaluate("channel.onmessage({data:'window:restored'});sent.length=0")
    green.hover()
    page.mouse.down()
    page.mouse.move(3,3)
    page.mouse.up()
    page.wait_for_timeout(800)
    assert page.evaluate("sent.filter(m=>m.startsWith('window:'))")==['window:armFull']
    page.evaluate("channel.onmessage({data:'window:fullscreen'})")
    assert page.locator('#windowMax').inner_text()=='退出全屏'
    assert page.locator('#barMax').text_content()=='退出全屏'
    assert '退出全屏' in page.locator('#windowMin').get_attribute('aria-label')
    page.locator('#windowMax').click()
    assert '正在退出全屏' in page.locator('#tools .windowCaption').inner_text()
    page.evaluate("channel.onmessage({data:'window:restored'})")
    assert page.locator('#windowMax').inner_text()=='最大化'
    page.evaluate("channel.onmessage({data:'window:normal'})")
    page.locator('#windowMax').click()
    assert page.evaluate("sent.includes('window:maximize')")
    page.evaluate("channel.onmessage({data:'window:maximized'})")
    assert page.locator('#windowMax').inner_text()=='还原'
    page.locator('#windowMax').click()
    page.evaluate("channel.onmessage({data:'window:restored'})")
    page.locator('#windowMin').click()
    assert page.evaluate("sent.includes('window:minimize')")
    page.evaluate("channel.onmessage({data:'window:minimized'})")
    assert page.locator('#windowMax').inner_text()=='确认中'
    page.wait_for_timeout(360)
    assert page.evaluate("sent.at(-1)")=='window:status'
    page.evaluate("channel.onmessage({data:'window:normal'})")
    page.locator('#windowClose').click()
    page.wait_for_timeout(810)
    assert not page.evaluate("sent.includes('window:close')")
    page.locator('#windowClose').click(delay=850)
    assert page.evaluate("sent.filter(m=>m==='window:close').length")==1
    page.evaluate("channel.onmessage({data:'window:closed'})")
    page.locator('#launcher').click()
    page.locator('#launcher').click(delay=600)
    assert page.locator('#windowMin').is_visible()
    page.evaluate("channel.onmessage({data:'window:normal'})")
    page.locator('#launcher').click()
    page.locator('#magnify').click()
    assert page.locator('#tools').is_hidden()
    assert page.locator('#magnify').get_attribute('aria-pressed') == 'true'
    page.locator('#magnify').click()
    assert page.locator('#magnify').get_attribute('aria-pressed') == 'false'
    page.locator('#fit').click()
    assert page.locator('#tools').is_hidden()
    page.locator('#launcher').click()
    page.locator('[data-icon=quality]').click()
    assert page.locator('#tools').is_visible()
    page.locator('[data-icon=help]').click()
    page.locator('#dismiss').click()
    assert page.locator('#tools').is_visible()
    page.locator('#launcher').click()
    page.locator('#keyboard:visible,#pad-k:visible').click()
    assert page.locator('#keyDock').is_visible()
    page.locator('#hideKeys').click()
    assert page.locator('#tools').is_hidden()
    page.locator('#launcher').click()
    page.set_viewport_size(dict(width=740,height=320))
    page.evaluate("document.querySelector('#toolBody').scrollTop=10000")
    offset=page.locator('#toolBody').evaluate("el=>el.scrollTop")
    assert offset>0
    page.locator('#linkToggle').click()
    assert page.locator('#tools').is_visible()
    assert page.locator('#toolBody').evaluate("el=>el.scrollTop")==offset
    page.locator('#launcher').click()
    assert page.locator('#tools').is_hidden()
    assert page.locator('#toolShade').is_hidden()
    page.evaluate("sent.length=0")
    page.locator('#barMax').click(delay=850)
    assert page.evaluate("sent.filter(m=>m.startsWith('window:'))")==['window:armFull','window:fullscreen']
    page.evaluate("channel.onmessage({data:'window:fullscreen'})")
    assert page.locator('#barMax').inner_text()=='退出全屏'
    assert page.locator('#windowMax').text_content()=='退出全屏'
    page.locator('#barMax').click()
    assert page.evaluate("sent.filter(m=>m.startsWith('window:')).at(-1)")=='window:maximize'
    page.evaluate("channel.onmessage({data:'window:maximized'})")
    assert page.locator('#barMax').inner_text()=='还原'
    page.evaluate("sent.length=0;toolbar.pollWindows()")
    assert page.evaluate("sent.includes('window:status')")
    page.evaluate("channel.onmessage({data:'window:unavailable'})")
    for key in ['#barClose','#barMin','#barMax']:
        assert page.locator(key).is_disabled()
    page.evaluate("channel.onmessage({data:'window:normal'})")
    assert page.locator('#barMax').inner_text()=='最大化'
    assert page.locator('#barMin').is_enabled()
    page.locator('#barMax').hover()
    page.mouse.down()
    page.evaluate("sent.length=0;toolbar.pollWindows()")
    assert not page.evaluate("sent.includes('window:status')")
    page.mouse.up()
    page.evaluate("channel.onmessage({data:'window:normal'})")
    page.locator('#launcher').click()
    page.evaluate('''()=>{
        window.slides=false;
        DesktopPreferences.slideControls=()=>slides;
        DesktopPreferences.setSlideControls=v=>slides=v;
    }''')
    page.locator('#slideMode').click(timeout=1500)
    assert page.evaluate('slides')
    assert page.locator('#tools').is_visible()
    page.locator('#launcher').click()
    page.evaluate("sent.length=0;toolbar.pollWindows();channel.onmessage({data:'window:unavailable'})")
    assert page.locator('#barClose').is_hidden() and page.locator('#barMax').is_hidden()
    page.locator('#barSlidePrev').click()
    page.locator('#barSlideNext').click()
    page.locator('#barSlideEnd').click()
    assert page.evaluate("sent.filter(s=>s.startsWith('{')).map(s=>JSON.parse(s).value)")==['Left','Right','Escape']
    assert not page.evaluate("sent.some(s=>s.startsWith('window:')&&s!=='window:status')")
    assert page.locator('#barMax').is_visible() and not page.evaluate('slides')
    page.evaluate("slides=true;toolbar.refreshWindows()")
    assert page.locator('#barSlideNext').is_visible()
    page.evaluate("slides=false;toolbar.refreshWindows()")
    assert page.locator('#barMax').is_visible()
    page.locator('#launcher').click(delay=600)
    page.locator('#slideMode').click()
    assert page.locator('#windowSlideNext').is_visible()
    page.locator('#windowMode').click()
    assert page.locator('#windowMax').is_visible()
    page.locator('#launcher').click()
    def scene(value):
        page.evaluate("value=>channel.onmessage({data:'window:'+value})",value)
    page.evaluate("""()=>{
        window.manual=true;slides=true;
        DesktopPreferences.manualSlideControls=()=>manual;
        DesktopPreferences.setSlideControls=(s,m)=>{slides=s;manual=m};
        toolbar.refreshWindows();
    }""")
    scene("normal:1")
    assert page.locator('#barSlideNext').is_visible()
    scene("normal:2")
    assert page.locator('#barMax').is_visible() and not page.evaluate("manual")
    scene("slideshow:1")
    assert page.locator('#barSlideNext').is_hidden()
    scene("slideshow:3")
    assert page.locator('#barSlideNext').is_visible()
    page.evaluate("sent.length=0;toolbar.pollWindows()")
    assert page.evaluate("sent.join()")=='window:status'
    scene("unavailable")
    assert page.locator('#barSlideNext').is_visible()
    scene("fullscreen:4")
    assert page.locator('#barMax').inner_text()=='退出全屏'
    scene("slideshow:5")
    page.locator('#launcher').click()
    page.locator('#windowMode').click()
    page.locator('#launcher').click()
    scene("slideshow:5")
    assert page.locator('#barSlideNext').is_hidden()
    scene("maximized:6")
    assert page.locator('#barMax').inner_text()=='还原'
    scene("slideshow:7")
    assert page.locator('#barSlideNext').is_visible()
    page.locator('#barSlideEnd').click()
    scene("slideshow:7")
    assert page.locator('#barSlideNext').is_hidden()
    scene("normal:8")
    assert page.locator('#barMax').inner_text()=='最大化'
    page.locator('#launcher').click()
    page.locator('#windowPicker').click()
    assert page.evaluate("sent.at(-1)")=="tools:list"
    page.evaluate("""()=>{
        const items=[{app:'Editor',id:'01234567-89ab-cdef-0123-456789abcdef',title:'<img src=x> '+ 'long'.repeat(30)}];
        channel.onmessage({data:'tools:'+JSON.stringify({kind:'windows',items})});
    }""")
    assert page.locator('#windowChoices img').count()==0
    page.locator('#windowChoices button').click()
    assert page.evaluate("sent.at(-1)")=='tools:focus:01234567-89ab-cdef-0123-456789abcdef'
    page.evaluate("channel.onmessage({data:'tools:'+JSON.stringify({kind:'selected',ok:true})})")
    assert page.locator('#tools').is_hidden()
    for kind,button,key in [('video','播放暂停','Space'),('document','查找','Cmd+F'),('code','保存','Cmd+S')]:
        page.evaluate("name=>toolbar.suggestScene(name)",kind)
        assert page.locator('#barSlideEnd').inner_text()==button
        page.locator('#barSlideEnd').click()
        assert page.evaluate("JSON.parse(sent.at(-1)).value")==key
    page.locator('#launcher').click()
    page.locator('#sceneMenu').click()
    page.locator('#scene-document').click()
    page.evaluate("toolbar.suggestScene('video')")
    assert page.locator('#barSlideNext').text_content()=='下一页'
    assert not errors,errors
    browser.close()
