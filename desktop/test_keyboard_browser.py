"""Exercise the actual WebRTC page without accessing any real input field or OS keyboard."""
from pathlib import Path
from playwright.sync_api import sync_playwright

assets = Path(__file__).resolve().parents[1] / 'app/src/main/assets'
html = (assets/'desktop/index.html').read_text().replace(
    '/*__CONTROLS__*/', (assets/'vnc/controls.js').read_text()
).replace('__CONFIG__', '{"control":true,"embedded":true}')

with sync_playwright() as pw:
    browser = pw.chromium.launch(channel='chrome')
    page = browser.new_page(has_touch=True,viewport=dict(width=372,height=798))
    errors = []
    page.on('pageerror', lambda e: errors.append(str(e)))
    page.set_content("""<script>
        window.DesktopPreferences={load:()=>'1,1,62,0,10',save(){},
            shortcuts:()=>'Tab,Escape',saveShortcuts:value=>window.saved=value};
        window.RTCPeerConnection=class {setRemoteDescription(){return new Promise(()=>{})} async getStats(){return []}};
        window.signals=[];window.prompt=(_,m)=>{signals.push(JSON.parse(m).type);return 'ok'};
    </script>""" + html)
    page.evaluate("""()=>{
        window.sent=[];
        pc.ondatachannel({channel:{readyState:'open',bufferedAmount:0,send:m=>sent.push(m)}});
        reported=true;paused=false;toolbar.live();
        window.tap=(kind='click')=>{send({kind,x:.5,y:.5});return JSON.parse(sent.at(-1)).value};
        window.reply=(id,kind)=>channel.onmessage({data:'focus:'+id+':'+kind});
    }""")
    pinned = page.locator('#keyStrip [data-chord]:not([data-chord="Backspace"])')
    assert pinned.all_text_contents()[:2] == ['Tab', 'Esc'], pinned.all_text_contents()
    dock=page.locator('#keyDock')
    field=page.locator('#keyDock form input')
    page.evaluate("reply(tap(),'none')")
    assert dock.is_hidden()
    page.evaluate("window.old=tap();window.last=tap();reply(old,'text')")
    assert dock.is_hidden()
    page.evaluate("reply(last,'text')")
    assert dock.is_visible() and field.evaluate('f=>document.activeElement===f')
    assert page.evaluate("signals.join()")=='show-keyboard'
    page.evaluate('sent.length=0')
    field.press_sequentially('ab')
    field.press('Backspace')
    field.press('Enter')
    def events():
        return page.evaluate("sent.map(s=>{const m=JSON.parse(s);return [m.kind,m.value]})")
    assert events()==[['text','a'],['text','b'],['key','Backspace'],['key','Enter']], events()
    assert page.locator('#keyDock form button').count()==0
    assert field.evaluate('f=>getComputedStyle(f).opacity')=='0'
    for name in ('Enter','Backspace'):
        box=page.locator(f'[data-key="{name}"]').bounding_box()
        assert box and box['x']>=0 and box['x']+box['width']<=372
    page.evaluate('sent.length=0')
    field.evaluate("""f=>{
        f.dispatchEvent(new CompositionEvent('compositionstart'));
        f.value='zhong';f.dispatchEvent(new InputEvent('input',{isComposing:true}));
        f.dispatchEvent(new KeyboardEvent('keydown',{key:'Enter',isComposing:true}));
        f.value='中';f.dispatchEvent(new CompositionEvent('compositionend',{data:'中'}));
        f.dispatchEvent(new InputEvent('input',{data:'中'}));
        for(const inputType of ['deleteContentBackward','insertLineBreak','insertParagraph'])
            f.dispatchEvent(new InputEvent('beforeinput',{inputType,cancelable:true}));
    }""")
    assert events()==[['text','中'],['key','Backspace'],['key','Enter'],['key','Enter']],events()
    assert not field.input_value()
    page.evaluate("sent.length=0")
    cmd=page.locator('[data-mod="Cmd"]')
    cmd.tap()
    assert cmd.get_attribute('aria-pressed')=='true'
    page.locator('[data-chord="Tab"]').tap()
    assert cmd.get_attribute('aria-pressed')=='false'
    page.locator('[data-chord="Cmd+Tab"]').tap()
    assert events()==[['shortcut','Cmd+Tab']]*2,events()
    toast=page.locator('#editToast')
    for key, label in [('C','已复制'),('X','已剪切'),('V','已粘贴')]:
        page.locator(f'[data-chord="Cmd+{key}"]').tap()
        token=page.evaluate("JSON.parse(sent.at(-1)).editID")
        assert token and toast.is_hidden()
        page.evaluate("id=>channel.onmessage({data:'clip:1:0:'+(id+1)+':ok'})",token)
        assert toast.is_hidden()
        page.evaluate("id=>channel.onmessage({data:'clip:1:0:'+id+':ok'})",token)
        assert toast.is_visible() and toast.text_content()==label
        page.wait_for_function("document.querySelector('#editToast').hidden",timeout=2000)
        page.evaluate("id=>channel.onmessage({data:'clip:1:0:'+id+':ok'})",token)
        assert toast.is_hidden()
    page.evaluate('desktopSyncNotice(true)')
    assert toast.text_content()=='已同步到 Mac'
    page.locator('#hideKeys').click()
    page.evaluate("reply(last,'text')")
    assert dock.is_hidden() and page.locator('#tools').is_hidden()
    page.evaluate("reply(tap('double'),'secure')")
    assert dock.is_visible() and field.get_attribute('type')=='password'
    page.evaluate("reply(tap(),'none')")
    assert dock.is_hidden()
    page.evaluate("window.last=tap();pendingFocus.time-=2000;reply(last,'text')")
    assert dock.is_hidden()
    page.evaluate("window.last=tap();desktopInput('pause-input');desktopInput('resume-input');reply(last,'text')")
    assert dock.is_hidden()
    page.evaluate("window.last=tap();config.control=false;reply(last,'text')")
    assert dock.is_hidden() and page.evaluate("signals.length")==2
    assert not errors,errors
    browser.close()
