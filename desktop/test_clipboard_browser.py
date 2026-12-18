"""Synthetic channel, no browser clipboard API or desktop permissions."""
from pathlib import Path
from playwright.sync_api import sync_playwright

assets = Path(__file__).resolve().parents[1] / "app/src/main/assets"
controls = (assets / "vnc/controls.js").read_text()
viewer = (assets / "vnc/viewer.js").read_text()
assert "clipboardPasteFrom" not in viewer and "navigator.clipboard" not in viewer
html = (assets / "desktop/index.html").read_text()
channel = html[html.index("function displayEnabled"):html.index("  setTimeout(()=>{if(channel.readyState")]
with sync_playwright() as pw:
    browser = pw.chromium.launch(channel="chrome")
    page = browser.new_page()
    page.set_content(html.split("<script>")[0])
    page.add_script_tag(content=controls)
    page.evaluate("""() => {
        window.toolbar=installDesktopToolbar({control:true,enabled:()=>true,editor:document.querySelector('form'),
            controls:{setMode(){},setSensitivity(){}},exit:document.querySelector('#end'),clear(){}});
        toolbar.live();
        document.querySelector('#launcher').click();
    }""")
    assert page.get_by_text("当前连接暂不支持自动同步").is_visible()
    page.add_script_tag(content="""
        const stopSound=()=>{};
        let switching=null,desktopControls={reset(){}},releasePointer=()=>{},
            video={requestVideoFrameCallback(fn){window.verify=fn}};
        let pc={},channel,config={embedded:true,control:true},reported=true,ended=false,paused=false,
            iceFailed=false,reportPlaying=()=>{},events=[],post=x=>events.push(x);
    """ + channel + """
        };
        pc.ondatachannel({channel:{readyState:'open',bufferedAmount:0,send:x=>events.push(x)}});
    """)
    page.evaluate("""() => {
        desktopClipboard('1:-1:0:1:');
        channel.onmessage({data:'clip:1:1:5:'});
        paused=true;
        desktopClipboard('2:5:0:1:YQ==');
        channel.onmessage({data:'clip:1:2:6:Yg=='});
        paused=false;config.control=false;
        desktopClipboard('2:5:0:1:YQ==');
        channel.onmessage({data:'clip:1:2:6:Yg=='});
    }""")
    assert page.evaluate("events") == ['clip:1:-1:0:1:', {'type':'clipboard', 'value':'1:1:5:'}]
    page.evaluate("""() => {
        config.control=true;
        channel.onmessage({data:'display:none'});
    }""")
    assert page.get_by_text("当前无法切换显示器").is_visible()
    page.evaluate("""() => {
        channel.onmessage({data:'display:list:token:2:1'});
    }""")
    page.get_by_text("显示器 2",exact=True).click(timeout=1500)
    assert page.evaluate("events.at(-1)") == "display:token:2"
    page.evaluate("""() => {
        channel.onmessage({data:'display:frame:old:5'});
        if(window.verify)throw Error("stale token");
        channel.onmessage({data:'display:frame:token:5'});
        verify(0,{rtpTimestamp:4294967295});
    }""")
    assert page.evaluate("switching") == "token"
    page.evaluate("verify(0,{rtpTimestamp:6})")
    assert page.evaluate("events.at(-1)") == "display:seen:token"
    assert page.evaluate("switching") is None
    browser.close()
