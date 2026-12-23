"""Local-only control tray tests using real browser touch dispatch and fake remote input."""
from pathlib import Path
from playwright.sync_api import sync_playwright
assets=Path(__file__).resolve().parents[1]/'app/src/main/assets'
html=(assets/'desktop/index.html').read_text().replace('/*__CONTROLS__*/',(assets/'vnc/controls.js').read_text()).replace('__CONFIG__','{"control":true,"embedded":true}')
with sync_playwright() as pw:
    browser=pw.chromium.launch(channel='chrome')
    page=browser.new_page(viewport=dict(width=372,height=798),has_touch=True)
    errors=[]
    page.on('pageerror',lambda err:errors.append(str(err)))
    page.set_content("""<script>
        window.sent=[]; window.store={};
        window.DesktopPreferences={load:()=>'1,1,62,0,10',save(){},saveMachine(){},
            tray:w=>store[w],saveTray:(w,s)=>store[w]=s};
        window.RTCPeerConnection=class {setRemoteDescription(){return new Promise(()=>{})} async getStats(){return []}};
    </script>"""+html)
    page.evaluate("""()=>{
        video.hidden=statusText.hidden=true;
        window.resizeVideo=(width,height)=>{
            Object.defineProperties(video,{videoWidth:{value:width,configurable:true},videoHeight:{value:height,configurable:true}});
            video.dispatchEvent(new Event('resize'));
        };
        resizeVideo(1920,1080);
        pc.ondatachannel({channel:{readyState:'open',bufferedAmount:0,send:m=>sent.push(m)}});
        reported=true;paused=false;toolbar.live();clearInterval(timer);
        channel.onmessage({data:'curtain:off:status'});
        window.kinds=()=>sent.filter(x=>x.startsWith('{')).map(x=>JSON.parse(x).kind);
    }""")
    for w,h in [(280,520),(320,568),(372,798),(430,932),(568,320),(798,372),(844,180),(768,1024),(1100,780)]:
        page.set_viewport_size(dict(width=w,height=h))
        page.wait_for_timeout(120)
        for mode in ['direct','trackpad']:
            page.evaluate("mode=>desktopControls.setMode(mode)",mode)
            page.wait_for_timeout(70)
            for key in ['#fit','#magnify','#pad-k' if mode=='trackpad' else '#keyboard']:
                assert page.locator('#controlZone '+key).is_visible(),(mode,key,w,h)
            for key in ['#directLeft','#directRight']:
                assert page.locator(key).is_visible()==(mode=='direct'),(mode,key,w,h)
            page.evaluate("channel.onmessage({data:'window:fullscreen'})")
            assert page.locator('#barMax').inner_text()=='退出全屏'
            failed=page.evaluate("""()=>{
                const bad=[];
                const areas=[...document.querySelectorAll('main,#trackpad,#controlZone button')].filter(el=>el.offsetWidth);
                for(const el of areas){
                    const r=el.getBoundingClientRect();
                    if(r.left<0||r.right>innerWidth+1||r.bottom>innerHeight+1||r.top<0||r.height<43||r.width<43)bad.push([el.id,r.width,r.height]);
                    if(el.matches('button')&&(!el.contains(document.elementFromPoint(r.x+r.width/2,r.y+r.height/2))||
                        el.scrollWidth>el.clientWidth+1))bad.push(['clipped',el.id]);
                    for(const other of areas){
                        if(other===el)continue;
                        const b=other.getBoundingClientRect();
                        if(r.left<b.right&&r.right>b.left&&r.top<b.bottom&&r.bottom>b.top)bad.push([el.id,other.id]);
                    }
                }
                return bad;
            }""")
            assert not failed,(w,h,mode,failed)
    # Simulate Android adjustResize without changing the physical orientation.
    for w,h,available in [(372,798,470),(390,844,365),(300,560,320),(320,568,280),
                          (844,390,190),(844,390,245),(768,1024,690)]:
        page.set_viewport_size(dict(width=w,height=h))
        page.wait_for_timeout(100)
        pad=page.locator('#trackpad')
        before=pad.bounding_box()
        page.locator('#pad-k').tap()
        assert page.locator('#keyDock').is_visible()
        assert pad.bounding_box()['height']<=before['height']+1
        page.set_viewport_size(dict(width=w,height=available))
        page.wait_for_timeout(100)
        assert page.locator('#pad-k').is_visible() and page.locator('#barMin').is_visible()
        assert page.evaluate("""()=>{
            const areas=[...document.querySelectorAll('main,#controlZone button,#trackpad')].filter(e=>e.offsetWidth);
            return areas.every(e=>{
                const r=e.getBoundingClientRect();
                return r.height>=43 && r.width>=43 && r.top>=0 && r.right<=innerWidth+1 &&
                    r.bottom<=document.getElementById('keyDock').getBoundingClientRect().top+1 &&
                    (e.tagName!=='BUTTON'||e.contains(document.elementFromPoint(r.x+r.width/2,r.y+r.height/2)));
            });
        }"""),(w,h,available)
        page.evaluate("window.dispatchEvent(new Event('desktopimehidden'))")
        page.set_viewport_size(dict(width=w,height=h))
        page.wait_for_timeout(100)
        assert page.locator('#keyDock').is_hidden() and pad.bounding_box()==before,(w,h)
    page.set_viewport_size(dict(width=372,height=798))
    page.wait_for_timeout(150)
    page.evaluate("desktopControls.setMode('direct');sent.length=0")
    page.locator('#directLeft').tap()
    page.locator('#directRight').tap()
    assert page.evaluate('kinds()')==['click','right']
    page.evaluate("desktopControls.setMode('trackpad');sent.length=0")
    page.wait_for_timeout(120)
    def center(selector,identifier):
        b=page.locator(selector).bounding_box()
        return dict(id=identifier,x=b['x']+b['width']/2,y=b['y']+b['height']/2)
    client=page.context.new_cdp_session(page)
    def touch(kind,points):
        client.send('Input.dispatchTouchEvent',{'type':'touch'+kind,'touchPoints':points})
    assert page.locator('#padLeft,#padRight,#padMouse').count()==0
    pad=center('#trackpad',2)
    fingers=[dict(pad,id=i,x=pad['x']+i*20) for i in range(3)]
    touch('Start',fingers)
    touch('Move',[dict(pt,x=pt['x']+60) for pt in fingers])
    touch('End',[])
    page.wait_for_timeout(280)
    assert page.evaluate("sent.filter(s=>s.startsWith('{')).map(s=>JSON.parse(s).value)")==['Cmd+Tab'],page.evaluate('sent')
    page.evaluate("sent.length=0")
    # Switching apps must not swallow the following scroll or right click.
    pair=fingers[:2]
    touch('Start',pair)
    page.evaluate("resizeVideo(1440,810)")
    touch('Move',[dict(pt,y=pt['y']-30) for pt in pair])
    touch('End',[])
    assert 'scroll' in page.evaluate('kinds()'),page.evaluate('kinds()')
    page.evaluate("sent.length=0")
    touch('Start',pair)
    page.evaluate("resizeVideo(1920,1080)")
    touch('End',[])
    assert page.evaluate('kinds()')==['right'],page.evaluate('kinds()')
    page.evaluate("sent.length=0")
    touch('Start',pair)
    page.evaluate("resizeVideo(1024,768)")
    touch('End',[])
    assert page.evaluate('kinds()')==[]
    page.evaluate("resizeVideo(1920,1080)")
    touch('Start',pair)
    for offset in range(10,71,10):
        touch('Move',[dict(pt,y=pt['y']-offset) for pt in pair])
        page.wait_for_timeout(12)
    touch('End',[])
    page.wait_for_timeout(490)
    events=page.evaluate('kinds()')
    assert len(events)>=3 and set(events)=={'scroll'},events
    # A frame between pointer releases must not cancel the entire glide.
    result=page.evaluate("""()=>{
        const target=document.querySelector('#trackpad'), r=target.getBoundingClientRect();
        const pt=(identifier,y)=>new Touch({identifier,target,clientX:r.x+identifier*30,clientY:r.y+y});
        const dispatch=(type,touches,changedTouches)=>target.dispatchEvent(
            new TouchEvent('touch'+type,{touches,changedTouches,bubbles:true,cancelable:true}));
        const raf=window.requestAnimationFrame, cancel=window.cancelAnimationFrame;
        const frames=new Map();
        let id=0;
        window.requestAnimationFrame=cb=>{frames.set(++id,cb);return id};
        window.cancelAnimationFrame=key=>frames.delete(key);
        function tick(offset){
            const callbacks=[...frames.values()];frames.clear();
            callbacks.forEach(cb=>cb(performance.now()+offset));
        }
        try{
            sent.length=0;
            let pair=[pt(1,130),pt(2,130)];
            dispatch('start',pair,pair);
            for(const y of [110,90,70,50]){
                pair=[pt(1,y),pt(2,y)];
                dispatch('move',pair,pair);
            }
            dispatch('end',[pair[1]],[pair[0]]);
            const moving=kinds().length;
            tick(16);
            const held=kinds().length;
            dispatch('end',[],[pair[1]]);
            tick(32);
            const released=kinds().length;
            dispatch('start',[pair[0]],[pair[0]]);
            tick(48);
            dispatch('cancel',[],[pair[0]]);
            return [moving,held,released,kinds().length];
        }finally{window.requestAnimationFrame=raf;window.cancelAnimationFrame=cancel}
    }""")
    assert result==[4,4,5,5],result
    page.evaluate("sent.length=0")
    touch('Start',pair)
    touch('End',[])
    page.wait_for_timeout(300)
    assert page.evaluate('kinds()')==['right'],page.evaluate('kinds()')
    page.evaluate("sent.length=0")
    # Simulate the WebView losing one pointer-up while the app switch is active.
    page.evaluate("""()=>{
        const target=document.querySelector('#trackpad'), r=target.getBoundingClientRect();
        const pt=(identifier,dx,dy)=>new Touch({identifier,target,clientX:r.x+dx,clientY:r.y+dy});
        const dispatch=(type,touches,changedTouches)=>target.dispatchEvent(
            new TouchEvent('touch'+type,{touches,changedTouches,bubbles:true,cancelable:true}));
        const three=[1,2,3].map(i=>pt(i,30*i,100));
        const moved=three.map((_,i)=>pt(i+1,90+30*i,100));
        dispatch('start',three,three);
        dispatch('move',moved,moved);
        dispatch('end',[moved[2]],moved.slice(0,2));
        const pair=[pt(4,60,110),pt(5,120,110)];
        dispatch('start',pair,pair);
        const scroll=[pt(4,60,90),pt(5,120,90)];
        dispatch('move',scroll,scroll);
        dispatch('end',[],scroll);
    }""")
    assert page.evaluate('kinds()')==['shortcut','scroll'],page.evaluate('kinds()')
    page.evaluate('sent.length=0')
    touch('Start',[pad])
    page.wait_for_timeout(550)
    pad['x']+=28
    touch('Move',[pad]);touch('End',[])
    assert page.evaluate('kinds()')==['down','drag','up'],page.evaluate('kinds()')
    page.evaluate('sent.length=0')
    touch('Start',[pad]);touch('Move',[center('#barMin',2)]);touch('End',[])
    page.wait_for_timeout(350)
    assert page.evaluate('sent.length')==0
    touch('Start',[pad]);page.wait_for_timeout(550);touch('Cancel',[])
    assert page.evaluate('kinds()')==['down','up']
    page.evaluate('sent.length=0')
    page.locator('#trackpad').tap()
    page.wait_for_timeout(320)
    second=dict(id=3,x=pad['x']-44,y=pad['y'])
    touch('Start',[pad,second]);touch('End',[])
    page.wait_for_timeout(310)
    assert page.evaluate('kinds()')==['click','right'],page.evaluate('kinds()')
    page.locator('#pad-s').tap();page.locator('#pad-o').tap()
    assert page.evaluate("sent.slice(-2).map(x=>JSON.parse(x).value)")==['Cmd+Tab','MissionControl']
    # Refresh the synthetic heartbeat after the layout sweep, as the live host would.
    page.evaluate("channel.onmessage({data:'curtain:off:status'})")
    assert page.locator('#pad-p').inner_text()=='开遮罩'
    page.locator('#pad-p').tap()
    assert page.evaluate("sent.at(-1)")=='curtain:on'
    page.evaluate("channel.onmessage({data:'curtain:on:phone'})")
    assert page.locator('#pad-p').get_attribute('aria-pressed')=='true'
    assert page.locator('#pad-p').inner_text()=='关遮罩'
    page.locator('#magnify').tap()
    assert page.locator('#magnify').inner_text()=='关放大镜'
    page.locator('#magnify').tap()
    assert page.locator('#magnify').inner_text()=='放大镜'
    page.locator('#pad-k').tap()
    assert page.locator('#pad-k').inner_text()=='收起键盘'
    assert page.locator('#keyDock').is_visible()
    page.locator('#hideKeys').tap()
    page.locator('#launcher').tap()
    page.locator('#traySetup').tap()
    page.locator('#trayEditor input').nth(1).uncheck()
    page.locator('.sortRow[data-id=k] .grip').drag_to(page.locator('.sortRow[data-id=o] .grip'))
    page.locator('#launcher').tap()
    assert page.locator('#barMin').is_hidden()
    assert page.evaluate("store.false.startsWith('sokp:')"),page.evaluate("store.false")
    page.set_viewport_size(dict(width=798,height=372))
    page.wait_for_timeout(150)
    assert page.locator('#barMin').is_visible()
    assert page.locator('#padShortcuts button').first.inner_text()=='键盘'
    page.set_viewport_size(dict(width=372,height=798))
    page.wait_for_timeout(150)
    assert page.locator('#barMin').is_hidden()
    assert page.locator('#padShortcuts button').first.inner_text()=='上个应用'
    # Android pad input uses physical pixels even when WebView drops a DOM
    # pointer-up or reports a two-finger tap as a single-finger tap.
    native=browser.new_page(viewport=dict(width=372,height=798),has_touch=True,device_scale_factor=3)
    native.on('pageerror',lambda err:errors.append(str(err)))
    native.set_content("""<style>body{margin:0}#desktopStage{height:760px}</style>
        <main></main><script>window.DesktopPreferences={trackpadBounds(...r){window.bounds=r}}</script>""")
    native.add_script_tag(path=str(assets/'vnc/controls.js'))
    native.evaluate("""()=>{
        window.events=[];
        installDesktopControls({root:document.querySelector('main'),control:true,enabled:()=>true,
            size:()=>[1920,1080],render(){},send:e=>events.push(e.kind)}).live();
        addEventListener('desktopappswipe',()=>events.push('switch'));
    }""")
    native.wait_for_function('window.bounds && bounds[3]>bounds[1]')
    native.evaluate("""()=>{
        const [l,t]=bounds;
        const p=(i,x=0,y=0)=>[i,l+150+i*120+x,t+360+y];
        const fire=desktopPadInput;
        fire(0,0,[p(0)]);fire(5,1,[p(0),p(1)]);fire(5,2,[p(0),p(1),p(2)]);
        fire(2,0,[0,1,2].map(i=>p(i,210)));
        fire(6,2,[p(0),p(1),p(2)]);fire(6,1,[p(0),p(1)]);
        fire(0,0,[p(0)]);fire(5,1,[p(0),p(1)]);
        fire(2,0,[p(0,0,-90),p(1,0,-90)]);
        fire(6,1,[p(0),p(1)]);fire(1,0,[p(0)]);
        fire(0,0,[p(0)]);fire(5,1,[p(0),p(1)]);
        fire(6,1,[p(0),p(1)]);fire(1,0,[p(0)]);
        fire(0,0,[p(0)]);fire(3,0,[]);
        const cover=document.body.appendChild(document.createElement('div'));
        cover.style='position:fixed;inset:0;z-index:1000';
        fire(0,0,[p(0)]);fire(1,0,[p(0)]);
        cover.remove();
    }""")
    native.locator('#trackpad').tap()
    native.wait_for_timeout(320)
    assert native.evaluate('events')==['switch','scroll','right'],native.evaluate('events')
    native.close()
    assert not errors,errors
    browser.close()
    print('18 layouts, touch isolation, long press drag, tap buttons, cancellation, actions and tray preferences passed')
