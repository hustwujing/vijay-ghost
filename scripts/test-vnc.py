"""Offline VNC UI integration test. Only synthetic frames and a fixed test secret."""
import base64
import struct
import time
from pathlib import Path
from playwright.sync_api import sync_playwright
from Crypto.Cipher import DES

ASSETS = Path(__file__).resolve().parents[1] / "app/src/main/assets/vnc"
CHALLENGE = bytes(range(16))
SECRET = 'test1234'
ACCOUNT = 'test-user'
ATTEMPT = '0123456789abcdef' * 2
STALE = 'f' * 32
APPLE_SECRET = 'example-only-测试'
REMOTE_REASON = b'private-server-text'
LEAK_MARKERS = (SECRET, ACCOUNT, APPLE_SECRET, REMOTE_REASON.decode())
issues = set()
INIT = (struct.pack(">HHBBBBHHHBBBxxxI", 96, 60, 32, 24, 0, 1, 255,255,255,16,8,0,4)+b'Test')
FRAME = struct.pack(">BBHHHHHi",0,0,1,0,0,96,60,0)+bytes([180,80,20,0])*96*60


def wait(page, condition):
    deadline=time.monotonic()+10
    while not page.evaluate(condition):
        if time.monotonic()>deadline:
            raise AssertionError(condition)
        time.sleep(.04)


def viewer(browser, mode):
    page=browser.new_page(viewport={"width":390,"height":844})
    page.set_default_timeout(25000)
    page.on("pageerror",lambda e: issues.add("unexpected script error"))
    page.on("console",lambda m: issues.add("unexpected console output") if
            any(token in m.text for token in LEAK_MARKERS) else None)
    def intercept(route):
        path=route.request.url.partition('https://vnc.invalid/')[2] or "index.html"
        file=ASSETS/path
        if file.is_file() and ASSETS in file.resolve().parents:
            route.fulfill(path=file)
        else:
            route.abort()
    page.route("**/*",intercept)
    page.goto("https://vnc.invalid/")
    page.evaluate("""mode=>{
        const pair = new MessageChannel();
        window.pipe=pair.port1; window.rx=[];
        pipe.onmessage=({data})=>rx.push(data);
        window.postMessage(mode,location.origin,[pair.port2]);
    }""",mode)
    wait(page,"rx.includes('start')")
    return page


def close(page):
    # Never print the DOM, messages, server reason, or password on failure.
    exposed=page.evaluate("""markers=>{
        const outputs=[document.body.innerText, location.href, JSON.stringify(localStorage),
            JSON.stringify(sessionStorage), ...rx.filter(x=>!x.startsWith('protocol:'))];
        return outputs.some(v=>markers.some(m=>v.includes(m)));
    }""",LEAK_MARKERS)
    assert "VNC" not in page.locator("body").inner_text()
    assert not exposed
    assert not issues
    page.close()


def send(page,data):
    if isinstance(data,bytes):
        prefix='b:'+ATTEMPT+':' if getattr(page,'flushed',False) else 'b:'
        data=prefix+base64.b64encode(data).decode()
    page.evaluate("s=>pipe.postMessage(s)",data)


def acknowledge(page):
    send(page,'auth-sent:'+ATTEMPT)
    page.flushed=True


def response(page,ack=True):
    wait(page,"rx.some(x=>x.startsWith('auth-response:'))")
    frame=page.evaluate("rx.splice(rx.findIndex(x=>x.startsWith('auth-response:')),1)[0]")
    _,attempt,body=frame.split(':',2)
    assert attempt==ATTEMPT
    if ack: acknowledge(page)
    return base64.b64decode(body)


def read(page):
    wait(page,"rx.some(x=>x.startsWith('protocol:0:'))")
    message=page.evaluate("rx.splice(rx.findIndex(x=>x.startsWith('protocol:0:')),1)[0]")
    return base64.b64decode(message.split(":",2)[2])


def handshake(page):
    send(page,'relay')
    send(page,'server')
    send(page,b'RFB 003.')
    send(page,b'889\n')
    assert read(page)==b'RFB 003.008\n'


def challenge(page, extra=b'', ack=True):
    handshake(page)
    send(page,bytes([2,1,2]))
    assert read(page)==bytes([2])
    send(page,CHALLENGE+extra)
    wait(page,"rx.includes('credential-request:VNC')")
    assert page.locator("form").count()==0
    send(page,'credential:VNC:'+ATTEMPT+':'+SECRET)
    answer=response(page,ack)
    expected=DES.new(bytes(int(f'{b:08b}'[::-1],2) for b in SECRET.encode()),DES.MODE_ECB).encrypt(CHALLENGE)
    assert answer==expected


def apple_parameters(page):
    handshake(page)
    # Password-only VNC is offered first. ARD should still be preferred.
    send(page,bytes([3,2]))
    send(page,bytes([1,30]))
    assert read(page)==bytes([30])
    # Synthetic server parameters. No connection to a real Mac or credentials.
    from Crypto.Util.number import getPrime
    prime=getPrime(512)
    return struct.pack(">HH",2,64)+prime.to_bytes(64,'big')+pow(2,1234567,prime).to_bytes(64,'big')


def apple_challenge(page, extra=b'', ack=True):
    send(page,apple_parameters(page)+extra)
    wait(page,"rx.includes('credential-request:ARD')")
    send(page,'credential:ARD:'+ATTEMPT+':'+ACCOUNT+'\n'+APPLE_SECRET)
    answer=response(page,ack)
    assert len(answer)==192 and ACCOUNT.encode() not in answer and APPLE_SECRET.encode() not in answer


def delayed_apple_challenge(browser,early=False):
    page=viewer(browser,'view')
    params=apple_parameters(page)
    send(page,params[:8])
    wait(page,"rx.includes('credential-request:ARD')")
    # Hold the credentials resume timer and the first real WebCrypto operation.
    # The final challenge fragment starts ARD encryption before the timer fires.
    page.evaluate("""()=>{
        const timer=window.setTimeout;
        window.setTimeout=(fn,ms,...args)=>{
            if(ms!==0 || fn.name!=='bound _initMsg')return timer(fn,ms,...args);
            window.setTimeout=timer;
            window.resumeHandshake=()=>fn(...args);
            return 0;
        };
        const subtle=crypto.subtle, original=subtle.importKey;
        subtle.importKey=async (...args)=>{
            subtle.importKey=original;
            await new Promise(resolve=>{window.completeCrypto=resolve});
            return original.apply(subtle,args);
        };
    }""")
    send(page,'credential:ARD:'+ATTEMPT+':'+ACCOUNT+'\n'+APPLE_SECRET)
    wait(page,"typeof window.resumeHandshake==='function'")
    send(page,params[8:])
    wait(page,"typeof window.completeCrypto==='function'")
    if early:
        send(page,b'\x00')
        wait(page,"rx.includes('stop')")
        assert page.evaluate("document.querySelector('#code').textContent.endsWith('PROTOCOL')")
        page.evaluate("completeCrypto()")
        assert_result(page,None)
    else:
        page.evaluate("resumeHandshake()")
        assert page.evaluate("!ended && !rx.includes('stop')")
        page.evaluate("completeCrypto()")
        assert len(response(page))==192
        send(page,bytes(4))
        assert read(page)==b'\x01'
        assert_result(page,'credential-accepted')
    close(page)


def assert_result(page, expected):
    assert page.evaluate("""expected=>{
        const results=rx.filter(x=>x.startsWith('credential-accepted')||x.startsWith('credential-rejected'));
        return (expected ? results.length===1 && results[0]===expected : !results.length)
            && Object.keys(rfb._rfbCredentials).length===0
            && rx.filter(x=>x.startsWith('credential-request:')).length<=1;
    }""",expected+':'+ATTEMPT if expected else None)


def wheel_gesture(page, mode):
    page.evaluate("""() => {
        rx.length=0;
        const target=rfb._canvas;
        desktopControls.setMode('pan');
        function gesture(type,...points){
            const changedTouches=points.map(([identifier,clientX])=>new Touch({target,identifier,clientX,clientY:350}));
            target.dispatchEvent(new TouchEvent(type,{changedTouches,bubbles:true,cancelable:true}));
        }
        gesture('touchstart',[1,90]);gesture('touchmove',[1,110]);gesture('touchstart',[2,210]);
        gesture('touchmove',[1,60],[2,260]);gesture('touchend',[1,60],[2,260]);
        if(desktopControls.geometry!=='free')throw Error('pan to pinch');
        desktopControls.setMode('trackpad');
        rfb._mousePos={x:0,y:0};
        function pair(type,y){
            const surface=document.querySelector('#trackpad')||target;
            const box=surface.getBoundingClientRect();
            const changedTouches=[1,2].map(identifier=>new Touch({
                target:surface,identifier,clientX:box.left+identifier*100,clientY:box.top+y-150
            }));
            surface.dispatchEvent(new TouchEvent(type,{changedTouches,bubbles:true,cancelable:true}));
        }
        pair('touchstart',200);
        for(let y=201;y<=221;y++)pair('touchmove',y);
        pair('touchend',221);
    }""")
    page.wait_for_timeout(300)
    masks=page.evaluate("""rx.filter(v=>v.startsWith('input:')||v.startsWith('release:'))
        .map(v=>atob(v.split(':')[2]).charCodeAt(1))""")
    assert masks==([8,0] if mode=='control' else []),masks
    if mode=='control':
        assert page.evaluate("atob(rx.find(v=>v.startsWith('input:')).split(':')[2]).charCodeAt(3)") == 48
    page.evaluate("desktopControls.setGeometry('fit')")


def cancel_pending_gestures(page):
    page.evaluate("""() => {
        rx.length=0;
        const target=document.querySelector('#trackpad');
        window.touch=(type,id)=>{
            const finger=new Touch({identifier:id,target,clientX:110,clientY:target.getBoundingClientRect().top+60});
            target.dispatchEvent(new TouchEvent(type,{changedTouches:[finger],bubbles:true,cancelable:true}));
        };
        touch('touchstart',81);
        if (!desktopControls.active)throw Error('missing gesture timer');
        rfb._mouseLastMoveTime=Date.now()+1000;
        rfb._handleMouseMove(70,80);
        if (!rfb._mouseMoveTimer)throw Error('missing motion timer');
    }""")
    send(page,'pause-input:4')
    send(page,'clear-input:4')
    send(page,'resume-input:5')
    page.wait_for_timeout(1200)
    assert page.evaluate("""!rfb.viewOnly && !rfb._mouseButtonMask && rfb._mouseMoveTimer==null &&
        !desktopControls.active && rfb._gestures._tracked.length===0 && !rfb._gestures._longpressTimeoutId &&
        !rx.some(v=>v.startsWith('input:') || v.startsWith('release:') || v.startsWith('b:'))""")
    page.evaluate("touch('touchend',81)")
    page.evaluate("touch('touchstart',82);touch('touchend',82)")
    wait(page, "rx.some(v=>v.startsWith('release:'))")
    assert page.evaluate("""rx.filter(v=>v.startsWith('input:') &&
        atob(v.split(':')[2]).charCodeAt(0)===5 && atob(v.split(':')[2]).charCodeAt(1)===1).length===1""")


def pending_desktop(browser):
    page=viewer(browser,'control')
    challenge(page)
    send(page,bytes(4))
    assert read(page)==b'\x01'
    send(page,INIT)
    wait(page,"rx.some(x=>x.startsWith('protocol:0:'))")
    page.evaluate("rx.length=0")
    return page


def check_keyboard_tray(browser):
    page=pending_desktop(browser)
    send(page,FRAME)
    wait(page,"rx.includes('live')")
    send(page,'resume-input:1')
    wait(page,'!rfb.viewOnly')
    page.locator('#guide button').first.click()
    field=page.locator('#input')
    def restored():
        page.wait_for_timeout(100)
        assert page.locator('#keyDock').is_hidden(), "VNC keyboard tray remained open"
        assert page.locator('#pad-k').is_visible() and page.locator('#barMin').is_visible()
        assert field.input_value()==''
    for action in ('key','button','ime'):
        page.locator('#pad-k').click()
        field.fill('sample')
        assert page.locator('#pad-k').is_visible()
        assert page.locator('#barMin').is_visible()
        if action=='key': field.press('Enter')
        elif action=='button': page.locator('[data-key="0xff0d"]').click()
        else: field.evaluate("""el=>el.dispatchEvent(new InputEvent('beforeinput',
            {inputType:'insertLineBreak',cancelable:true}))""")
        restored()
    page.locator('#pad-k').click()
    page.locator('#reveal').click()
    field.fill('line')
    field.press('Enter')
    assert page.locator('#keyDock').is_visible()
    page.evaluate("window.dispatchEvent(new Event('desktopimehidden'))")
    restored()
    page.locator('#launcher').click()
    page.locator('#slideMode').click()
    page.locator('#launcher').click()
    page.evaluate('rx.length=0')
    for action in ('Prev','Next','End'):
        page.locator('#barSlide'+action).click()
    wait(page,"rx.filter(x=>x.startsWith('input:')).length>=3 && rx.filter(x=>x.startsWith('release:')).length>=3")
    keys=[base64.b64decode(s.split(':')[2]) for s in page.evaluate('rx') if s.startswith('input:')]
    assert [int.from_bytes(k[4:8],'big') for k in keys if k[:2]==bytes([4,1])]==[0xff51,0xff53,0xff1b]
    assert page.locator('#barMax').is_disabled() and page.locator('#barSlideEnd').is_hidden()
    close(page)


def verify_first_pixels(browser,case):
    page=pending_desktop(browser)
    def rect(codec,data=b'',width=96,height=60):
        return struct.pack(">HHHHi",0,0,width,height,codec)+data
    def update(*rectangles):
        return struct.pack(">BBH",0,0,len(rectangles))+b''.join(rectangles)
    def before_live():
        send(page,'resume-input:1')
        page.wait_for_timeout(140)
        assert page.evaluate("""!live && !ended && paused && rfb.viewOnly && !rx.includes('live') &&
            !rx.some(x=>x.startsWith('input:')) && !$('panel').hidden && $('tools').hidden"""),case
    def h264(data,flag):
        return rect(50,struct.pack(">II",len(data),flag)+data)
    copy=rect(1,struct.pack(">HH",0,0))
    fill=rect(7,bytes([0x80,40,120,80]))

    if case=='h264':
        # 96x60 gray IDR encoded with libx264 baseline. Only SPS, PPS and IDR units.
        frame=base64.b64decode('AAAAAWdCwAraGJ+4QAAAAwBAAAAMo8SJqAAAAAFozg/IAAAAAWWIhDomKAAIb0nJycnJ1111111111111111114=')
        send(page,update(h264(b'',1)))
        wait(page,"rx.includes('ack')")
        before_live()
        send(page,update(h264(frame[:33],2)))
        before_live()
        send(page,update(h264(frame,0)))
        expected=[191,191,191]
    elif case=='copy':
        send(page,update(copy))
        wait(page,"rx.includes('ack')")
        before_live()
        send(page,FRAME)
        expected=[180,80,20]
    elif case=='resize':
        # A reset after a scheduled fill invalidates that same update, and a
        # resize before the next paint invalidates a queued first-frame signal.
        send(page,update(fill,rect(-223,width=108)))
        wait(page,"rfb._fbWidth===108")
        before_live()
        send(page,update(fill)+update(rect(-223))+update(copy))
        wait(page,"rfb._fbWidth===96")
        before_live()
        send(page,update(fill))
        expected=[40,120,80]
    else:
        raise AssertionError(case)
    wait(page,"rx.includes('live')")
    pixels=page.evaluate("Array.from(rfb._canvas.getContext('2d').getImageData(10,10,1,1).data)")
    assert all(abs(a-b)<6 for a,b in zip(pixels,expected)), (case,pixels)
    assert page.evaluate("paused && rfb.viewOnly")
    send(page,'resume-input:1')
    wait(page,"!paused && !rfb.viewOnly")
    if case=='resize':
        send(page,update(rect(-223,width=100))+update(copy))
        wait(page,"rfb._fbWidth===100")
        page.wait_for_timeout(140)
        assert page.evaluate("paused && rfb.viewOnly")
        send(page,update(fill))
        wait(page,"!paused && !rfb.viewOnly")
    assert page.evaluate("rx.filter(x=>x==='live').length===1")
    close(page)


def delayed_first_update(browser, cancel=False):
    page=pending_desktop(browser)
    # Defer loading an actual Tight JPEG. The pinned decoder must wait for
    # the image before it can flip the entire backbuffer onto the visible canvas.
    encoded=page.evaluate("""() => {
        const color=document.createElement('canvas');
        color.width=48;color.height=60;
        const ctx=color.getContext('2d');
        ctx.fillStyle='rgb(20,160,80)';ctx.fillRect(0,0,48,60);
        const NativeImage=Image;
        window.Image=class extends NativeImage {
            set src(value) {
                if(value.startsWith('data: image/jpeg')) {
                    this.held=true;
                    window.releaseImage=()=>{this.held=false;super.src=value};
                } else super.src=value;
            }
            get complete(){return !this.held && super.complete}
        };
        window.pixels=()=>[12,72].map(x=>Array.from(
            rfb._canvas.getContext('2d').getImageData(x,10,1,1).data).slice(0,3));
        return color.toDataURL('image/jpeg',1).split(',')[1];
    }""")
    jpeg=base64.b64decode(encoded)
    assert 128 <= len(jpeg) < 16384
    def waiting_for_frame():
        page.wait_for_timeout(130)
        assert page.evaluate("""!live && paused && rfb.viewOnly && !rx.includes('live') &&
            !rx.some(x=>x.startsWith('input:')) && !$('panel').hidden && $('tools').hidden""")
        assert page.evaluate("pixels()[0]")[0] != 180
    # Neither an empty update nor a LastRect pseudo-rectangle is a frame.
    send(page,bytes(4)+struct.pack(">BBHHHHHi",0,0,1,0,0,0,0,-224))
    waiting_for_frame()
    send(page,struct.pack(">BBHHHHHi",0,0,2,0,0,48,60,0)+bytes([180,80,20,0])*48*60)
    wait(page,"rfb._FBU.rects===1")
    waiting_for_frame()
    send(page,struct.pack(">HHHHiBBB",48,0,48,60,7,0x90,0x80|(len(jpeg)&127),len(jpeg)>>7)+jpeg)
    wait(page,"typeof window.releaseImage==='function' && rfb._display.pending() && !rfb._FBU.rects")
    waiting_for_frame()
    if cancel:
        send(page,'dispose')
        wait(page,"ended")
    page.evaluate("releaseImage()")
    wait(page,"!rfb._display.pending()")
    if cancel:
        page.wait_for_timeout(130)
        assert page.evaluate("ended && !rx.includes('live')")
    else:
        wait(page,"rx.includes('live')")
        assert page.evaluate("rx.filter(x=>x==='live').length===1 && paused && rfb.viewOnly && $('panel').hidden")
        left,right=page.evaluate("pixels()")
        assert left==[180,80,20] and all(abs(a-b)<5 for a,b in zip(right,[20,160,80]))
        send(page,'resume-input:1')
        wait(page,"!rfb.viewOnly")
    close(page)


def connected(browser,mode,apple=False):
    page=viewer(browser,mode)
    send(page,'pause-input:0')
    wait(page,"rfb.viewOnly")
    if apple: apple_challenge(page)
    else: challenge(page)
    send(page,bytes(2))
    assert_result(page,None)
    send(page,bytes(2))
    assert read(page)==b'\x01'
    assert_result(page,'credential-accepted')
    send(page,INIT)
    wait(page,"rx.filter(x=>x.startsWith('protocol:0:')).length>0")
    page.evaluate("rx.length=0")
    for i in range(0,len(FRAME),5000): send(page,FRAME[i:i+5000])
    wait(page,"rx.includes('live')")
    assert page.locator('#panel').is_hidden()
    assert page.locator('#guide').is_visible()
    page.locator('#dismiss').click()
    assert page.locator('header').is_hidden() and page.locator('#tools').is_hidden()
    page.locator('#launcher').click()
    if mode == 'view':
        assert page.locator('.windowBox').count() == 0
        assert page.locator('#trackpad').count() == 0
    else:
        assert page.locator('#windowMin').is_hidden()
    page.locator('#details').click()
    wait(page,"rx.includes('details')")
    assert page.locator('#tools').is_visible()
    page.locator('#launcher').click()
    send(page,'resume-input:1')
    wait(page,"rfb.viewOnly" if mode=="view" else "!rfb.viewOnly")
    if mode=='control':
        page.locator('#launcher').click(delay=600)
        assert page.locator('#windowMin').is_visible()
        assert page.locator('#windowMax').is_disabled()
        page.locator('#launcher').click()
    page.locator('#linkMeter').click()
    assert '兼容连接' in page.locator('#linkMode').inner_text()
    assert page.locator('#value-size').inner_text() == '96×60'
    page.locator('#linkClose').click()
    page.locator('#launcher').click()
    page.locator('#tools').wait_for(state="visible")
    page.locator('#launcher').click()
    assert page.locator('canvas').first.evaluate("e=>Array.from(e.getContext('2d').getImageData(10,10,1,1).data)")[:3]==[180,80,20]
    send(page,'handshake:on')
    wait(page,"prioritizing")
    page.evaluate('rx.length=0')
    send(page,FRAME)
    wait(page,"!!queuedUpdate")
    assert not page.evaluate("rx.some(m=>m.startsWith('protocol:'))")
    if mode=='control':
        page.evaluate("desktopControls.click('right')")
        wait(page,"rx.some(m=>m.startsWith('input:'))")
    send(page,'handshake:off')
    wait(page,"!prioritizing && !queuedUpdate && rx.some(m=>m.startsWith('protocol:'))")
    assert page.evaluate("rx.filter(m=>m.startsWith('protocol:')).length")==1
    send(page,bytes([150]))
    wait(page,"rfb._enabledContinuousUpdates")
    send(page,'handshake:on')
    wait(page,"stopPush")
    send(page,bytes([150]))
    wait(page,"!stopPush && !!queuedUpdate")
    send(page,'handshake:off')
    wait(page,"!prioritizing && rfb._enabledContinuousUpdates")
    page.evaluate("rx.length=0")
    page.locator('canvas').first.click()
    if mode=='control':
        page.locator('#launcher').click()
        page.evaluate("window.beforeLens=rx.length")
        assert page.evaluate("!!document.querySelector('#magnify')")
        page.evaluate("window.initialView=desktopControls.snapshot(); document.querySelector('#magnify').click()")
        assert page.locator('#tools').is_visible()
        page.locator('#launcher').click()
        for width,height,touch_mode in [(390,844,'direct'),(844,390,'trackpad')]:
            page.set_viewport_size(dict(width=width,height=height))
            # The tray changes the canvas width. Settle its resize before placing
            # the cursor at the edge, otherwise the previous layout clamps the view.
            page.evaluate("""mode=>{
                desktopControls.setMode(mode);
                return new Promise(done=>requestAnimationFrame(()=>requestAnimationFrame(()=>done())));
            }""",touch_mode)
            page.evaluate("mode=>desktopControls.restore(['free',2000000,750000,250000,990000,10000,mode,10])",touch_mode)
            page.wait_for_function("""() => {
              const lens=document.querySelector('#lens'), box=lens.getBoundingClientRect();
              return box.width>0 && box.left>=0 && box.right<=innerWidth && box.top>=0 &&
                box.bottom<=innerHeight && lens.getContext('2d').getImageData(
                  lens.width/2,lens.height/2,1,1).data[3]===255;
            }""",timeout=3000)
        page.set_viewport_size(dict(width=390,height=844))
        assert not page.evaluate("rx.slice(beforeLens).some(v=>v.startsWith('input:'))")
        page.evaluate("document.querySelector('#magnify').click();desktopControls.restore(initialView)")
        # Android Back must clear the shortcut strip without any transport switch.
        for w,h,available in [(372,798,539),(798,372,217)]:
            page.set_viewport_size(dict(width=w,height=h))
            page.evaluate("desktopControls.setMode('trackpad')")
            pad=page.locator('#trackpad')
            page.wait_for_timeout(120)
            before=pad.bounding_box()
            page.locator('#pad-k').click(timeout=2500)
            page.set_viewport_size(dict(width=w,height=available))
            page.wait_for_timeout(120)
            assert page.locator('#keyDock').is_visible()
            assert page.locator('#pad-k').is_visible() and page.locator('#barMin').is_visible()
            assert pad.bounding_box()['height']<=before['height']+1
            page.set_viewport_size(dict(width=w,height=h))
            page.evaluate("window.dispatchEvent(new Event('desktopimehidden'))")
            page.wait_for_timeout(120)
            assert page.locator('#keyDock').is_hidden()
            assert pad.bounding_box()==before,(w,h,before,pad.bounding_box())
        page.set_viewport_size(dict(width=390,height=844))
        page.evaluate("desktopControls.restore(initialView)")
        page.wait_for_timeout(120)
        page.locator('#keyboard:visible,#pad-k:visible').click()
        field=page.locator('#input')
        field.press_sequentially('abc')
        assert field.input_value()=='abc' and field.get_attribute('type')=='password'
        page.locator('#reveal').click()
        assert field.input_value()=='abc' and field.get_attribute('type')=='text'
        field.press('Backspace')
        assert field.input_value()=='ab'
        page.locator('button[data-key="0xff08"]').click()
        assert field.input_value()=='a'
        # A committed IME value may be reported by both compositionend and input.
        field.evaluate('''el=>{
          el.dispatchEvent(new CompositionEvent('compositionstart'));
          el.value='aeb';el.dispatchEvent(new InputEvent('input',{isComposing:true}));
          el.value='a中';el.dispatchEvent(new CompositionEvent('compositionend'));
          el.dispatchEvent(new InputEvent('input'));
        }''')
        assert field.input_value()=='a中'
        field.evaluate("""el=>el.dispatchEvent(new KeyboardEvent('keydown',{key:'Enter',repeat:true}))""")
        page.locator('button[data-key="0xff0d"]').click()
        assert field.input_value()=='' and field.get_attribute('type')=='password'
        wait(page,"rx.some(x=>x.startsWith('input:') && atob(x.split(':')[2]).charCodeAt(0)==4 && atob(x.split(':')[2]).charCodeAt(7)==13)")
        packets=[base64.b64decode(s.split(':')[2]) for s in page.evaluate("rx") if s.startswith('input:')]
        down=[int.from_bytes(s[4:8],'big') for s in packets if s[:2]==bytes([4,1])]
        assert down==[97,98,99,0xff08,0xff08,0x1004e2d,0xff0d],down
        field.fill('xyz')
        canvas = page.locator('canvas').first.bounding_box()
        page.mouse.move(canvas['x']+canvas['width']/2,canvas['y']+canvas['height']/2)
        page.mouse.down()
        page.keyboard.down('Shift')
        wait(page, "rx.some(x=>x.startsWith('input:1:') && atob(x.split(':')[2]).charCodeAt(1)===1)")
        page.evaluate("document.querySelector('#magnify').click()")
        wait(page,"document.querySelector('#lens').width>0")
        send(page,'pause-input:2')
        wait(page,"rfb.viewOnly && document.querySelector('#lens').width===0")
        page.evaluate("document.querySelector('#magnify').click()")
        send(page,'clear-input:2')
        wait(page,"rx.includes('cleared:2:'+JSON.stringify(desktopControls.snapshot()))")
        wait(page, "rx.filter(x=>x.startsWith('release:2:')).length===2")
        releases=[base64.b64decode(v.split(':')[2]) for v in page.evaluate('rx') if v.startswith('release:2:')]
        assert sorted((frame[0],frame[1]) for frame in releases)==[(4,0),(5,0)]
        page.keyboard.up('Shift')
        page.mouse.up()
        wait(page,"rfb.viewOnly && !document.getElementById('input').value")
        page.evaluate("rx.length=0")
        field.evaluate("""el=>el.dispatchEvent(new KeyboardEvent('keydown',{key:'Enter',repeat:true}))""")
        assert field.is_hidden()
        page.locator('button[data-key="0xff0d"]').evaluate('b=>b.click()')
        page.locator('canvas').first.click()
        assert not page.evaluate("rx.some(x=>x.startsWith('input:') && [4,5].includes(atob(x.split(':')[2]).charCodeAt(0)))")
        send(page,'resume-input:3')
        wait(page,'!rfb.viewOnly')
        page.locator('canvas').first.click()
        page.locator('#keyboard:visible,#pad-k:visible').click()
        field.evaluate("""el=>el.dispatchEvent(new KeyboardEvent('keydown',{key:'Enter',repeat:true}))""")
        page.locator('button[data-key="0xff0d"]').click()
        wait(page,"rx.some(x=>x.startsWith('input:') && atob(x.split(':')[2]).charCodeAt(0)==4)")
        page.evaluate('window.chordStart=rx.length')
        page.locator('[data-chord="Cmd+C"]').click()
        wait(page,"rx.slice(chordStart).filter(x=>x.startsWith('release:')).length===2")
        frames=[base64.b64decode(v.split(':')[2]) for v in page.evaluate('rx.slice(chordStart)') if v.startswith(('release:', 'input:'))]
        assert [(v[1],int.from_bytes(v[4:8],'big')) for v in frames]==[(1,0xffeb),(1,99),(0,99),(0,0xffeb)]
        page.locator('#hideKeys').click()
        assert field.input_value()==''
        assert page.locator('#tools').is_hidden()
    else:
        assert not page.locator('#keyboard').is_visible()
    events=[base64.b64decode(s.split(':')[2])[0] for s in page.evaluate("rx") if s.startswith('input:')]
    assert (5 in events)==(mode=='control'),events
    assert (4 in events)==(mode=='control'),events
    wheel_gesture(page,mode)
    if mode=='control':cancel_pending_gestures(page)
    page.locator('#launcher').click()
    page.locator('#exit').click()
    wait(page,"rx.includes('exit')")
    close(page)


if __name__=='__main__':
    with sync_playwright() as pw:
        browser=pw.chromium.launch(channel="chrome")
        page=viewer(browser,'view')
        for width,height in [(372,750),(750,310),(300,450)]:
            page.set_viewport_size({"width":width,"height":height})
            assert page.evaluate("""()=>{
                const panel=document.querySelector('#panel').getBoundingClientRect();
                return ['#title','#steps','li.active','#note'].every(selector=>{
                    const element=document.querySelector(selector);
                    const r=element.getBoundingClientRect();
                    return r.width>0 && r.top>=panel.top && r.bottom<=panel.bottom &&
                        r.left>=panel.left && r.right<=panel.right && element.scrollWidth<=element.clientWidth;
                });
            }"""), (width,height)
        close(page)
        check_keyboard_tray(browser)
        for case in ('h264','copy','resize'):
            verify_first_pixels(browser,case)
            print("First pixel and input gate passed:",case)
        delayed_first_update(browser)
        delayed_first_update(browser,cancel=True)
        print("Complete first update, delayed JPEG flush, both canvas regions and cancellation passed")
        for auth in (challenge,apple_challenge):
            for timing in ('early','split','failed','stale-ack','stale-data','queued'):
                page=viewer(browser,'view')
                auth(page,ack=False)
                if timing=='early':
                    send(page,struct.pack(">I",1))
                elif timing=='split':
                    send(page,bytes(1))
                    acknowledge(page)
                    send(page,bytes(3))
                elif timing=='failed':
                    send(page,'error:SSH')
                    acknowledge(page)
                    send(page,bytes(4))
                elif timing=='stale-ack':
                    send(page,'auth-sent:'+STALE)
                    send(page,bytes(4))
                elif timing=='stale-data':
                    acknowledge(page)
                    send(page,'b:'+STALE+':AAAAAQ==')
                else:
                    # Read before the write completed, delivered after its ack.
                    acknowledge(page)
                    send(page,'b:AA==')
                    send(page,bytes(3))
                wait(page,"rx.includes('stop')")
                assert_result(page,None)
                close(page)
        print("Native flush required for both schemes, stale generations and early bytes refused")
        delayed_apple_challenge(browser)
        delayed_apple_challenge(browser,early=True)
        print("Split ARD challenge tolerates empty resume and rejects queued data during WebCrypto")
        for auth in (challenge,apple_challenge):
            for early in (struct.pack(">I",0),struct.pack(">I",1),b'\x00'):
                page=viewer(browser,'view')
                auth(page,extra=early)
                # The response has now been sent. Even a partial status queued
                # before that transition must invalidate this exchange.
                send(page,bytes(4-len(early))+b'\x00')
                wait(page,"rx.includes('stop') || rx.some(x=>x.startsWith('credential-accepted'))")
                assert page.evaluate("document.querySelector('#code').textContent.endsWith('PROTOCOL')")
                assert_result(page,None)
                close(page)
            page=viewer(browser,'view')
            auth(page)
            page.evaluate("rx.length=0")
            send(page,bytes(3))
            wait(page,"rx.includes('ack')")
            assert_result(page,None)
            send(page,bytes([1]))
            wait(page,"rx.includes('stop')")
            assert_result(page,'credential-rejected')
            close(page)
        print("Premature VNC and ARD results refused, fragmented rejections recognized")
        connected(browser,'control',apple=True)
        print("ARD preference, username, encrypted response and first frame passed")
        for mode in ('view','control'):
            connected(browser,mode)
            print("Frame, input and disconnect passed:",mode)
        page=viewer(browser,'view')
        handshake(page)
        send(page,b'\x01\x01')
        wait(page,"document.querySelector('#code').textContent.endsWith('SCHEME')")
        assert_result(page,None)
        close(page)
        # RFB 3.3 allows a server to pick a scheme. Never allow "None".
        page=viewer(browser,'view')
        send(page,b'RFB 003.003\n')
        assert read(page)==b'RFB 003.003\n'
        send(page,struct.pack(">I",1))
        wait(page,"rx.includes('stop')")
        assert_result(page,None)
        assert not page.evaluate("rx.some(x=>x.startsWith('protocol:'))")
        close(page)
        # No security types. noVNC reports a security failure with status 1
        # without ever sending a password.
        page=viewer(browser,'view')
        handshake(page)
        send(page,struct.pack(">BI",0,len(REMOTE_REASON))+REMOTE_REASON)
        wait(page,"rx.includes('stop')")
        assert_result(page,None)
        close(page)
        for status in (1,2,255):
            page=viewer(browser,'view')
            challenge(page)
            send(page,struct.pack(">II",status,len(REMOTE_REASON))+REMOTE_REASON)
            wait(page,"rx.includes('stop')")
            assert_result(page,'credential-rejected' if status==1 else None)
            if status==1:
                assert page.evaluate("document.querySelector('#code').textContent.endsWith('AUTH')")
                page.locator('#retry').click()
                wait(page,"rx.includes('retry')")
            close(page)
        page=viewer(browser,'control')
        apple_challenge(page)
        send(page,struct.pack(">I",1))
        wait(page,"rx.includes('stop')")
        assert_result(page,'credential-rejected')
        assert page.evaluate("document.querySelector('#code').textContent.endsWith('ACCOUNT')")
        close(page)
        for failure in ('error:TIMEOUT','error:SERVICE','dispose'):
            page=viewer(browser,'view')
            challenge(page)
            send(page,failure)
            wait(page,"ended")
            assert_result(page,None)
            close(page)
        page=viewer(browser,'view')
        handshake(page)
        send(page,bytes([1,2]))
        assert read(page)==bytes([2])
        send(page,CHALLENGE)
        wait(page,"rx.includes('credential-request:VNC')")
        send(page,'credential:ARD:'+ATTEMPT+':'+ACCOUNT+'\n'+APPLE_SECRET)
        wait(page,"rx.includes('stop')")
        assert not page.evaluate("rx.some(x=>x.startsWith('protocol:'))")
        assert_result(page,None)
        close(page)
        page=viewer(browser,'view')
        handshake(page)
        send(page,bytes([1,30]))
        assert read(page)==bytes([30])
        send(page,bytes([0]))
        wait(page,"rx.includes('credential-request:ARD')")
        # Even with an incomplete ARD challenge, disposal drops the plaintext.
        send(page,'credential:ARD:'+ATTEMPT+':'+ACCOUNT+'\n'+APPLE_SECRET)
        wait(page,"Object.hasOwn(rfb._rfbCredentials,'password')")
        send(page,'dispose')
        wait(page,"ended")
        assert_result(page,None)
        close(page)
        print("Explicit results, negotiation failures, wrong scope, disconnect and privacy checks passed")
        browser.close()
