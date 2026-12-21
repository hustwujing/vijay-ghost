import AppKit

@main struct TestSlideScene {
    @MainActor static func main() {
        for suite in ["com.microsoft.Powerpoint","com.apple.iWork.Keynote","org.libreoffice.script","com.kingsoft.wpsoffice.mac"] {
            precondition(SlideScene.matches(bundle:suite,title:"",elevated:true,coversDisplay:true))
            precondition(!SlideScene.matches(bundle:suite,title:"Editing",elevated:false,coversDisplay:true))
            precondition(!SlideScene.matches(bundle:suite,title:"",elevated:true,coversDisplay:false))
            precondition(SlideScene.matches(bundle:suite,title:"幻灯片放映 - Demo",elevated:false,coversDisplay:true))
        }
        precondition(SlideScene.matches(bundle:"com.microsoft.Powerpoint",title:"PowerPoint Slide Show - Demo",elevated:false,coversDisplay:false))
        precondition(SlideScene.matches(bundle:"com.google.Chrome",title:"Slide Show - Demo - Google Slides",elevated:false,coversDisplay:true))
        for video in ["Movie","Google Slides","Keynote review","Slide Show - YouTube"] {
            precondition(!SlideScene.matches(bundle:"com.apple.Safari",title:video,elevated:true,coversDisplay:true))
        }
        precondition(!SlideScene.matches(bundle:"other",title:"Slide Show",elevated:true,coversDisplay:true))
        var scene=SlideScene()
        let area=CGRect(x:-1440,y:0,width:1440,height:900)
        for (value,pid,expected) in [("normal",1,1),("fullscreen",1,1),("slideshow",1,2),
                                     ("slideshow",1,2),("maximized",1,3),("normal",2,4)] {
            precondition(scene.report(value,pid:pid_t(pid),bounds:area)=="\(value):\(expected)")
        }
        precondition(scene.report("normal",pid:2,bounds:area.offsetBy(dx:1440,dy:0))=="normal:5")
        if let app=NSWorkspace.shared.frontmostApplication {
            print("Live front surface classified as slides:",SlideScene.showing(app,on:CGDisplayBounds(CGMainDisplayID())))
        }
        print("Slide scene tests passed")
    }
}
