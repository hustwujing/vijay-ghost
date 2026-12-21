import AppKit

// Window titles are examined locally. Only a state and a session-local generation
// cross the capture pipe. A full-size editor or a full-screen video is not a show.
struct SlideScene {
    private static let suites: Set<String> = [
        "com.microsoft.powerpoint", "com.apple.iwork.keynote", "org.libreoffice.script",
        "org.openoffice.script", "com.kingsoft.wpsoffice.mac", "com.kingsoft.wpsoffice.mac.global",
        "com.kingsoft.wpsoffice.mac.cn", "com.kingsoft.wpp"
    ]
    private static let browsers: Set<String> = [
        "com.apple.safari", "com.google.chrome", "org.mozilla.firefox", "com.microsoft.edgemac",
        "com.brave.browser", "company.thebrowser.browser", "org.chromium.chromium"
    ]
    static func matches(bundle:String, title:String, elevated:Bool, coversDisplay:Bool) -> Bool {
        let id=bundle.lowercased()
        let native=suites.contains(id)
        guard native || browsers.contains(id) else { return false }
        if native && elevated && coversDisplay { return true }
        let text=title.lowercased().trimmingCharacters(in:.whitespacesAndNewlines)
        let markers=["powerpoint slide show","powerpoint 幻灯片放映","幻灯片放映","幻燈片放映",
                     "slide show","slideshow","keynote live","播放幻灯片"]
        let explicit=markers.contains { label in
            text==label || [" - "," – "," — ",": ","："].contains { separator in
                text.hasPrefix(label+separator) || text.hasSuffix(separator+label)
            }
        }
        if native { return explicit && (coversDisplay || elevated || text.hasPrefix("powerpoint ")) }
        return coversDisplay && explicit &&
            ["google slides","google 幻灯片","powerpoint","keynote","腾讯文档","飞书幻灯片"].contains { text.contains($0) }
    }

    @MainActor static func showing(_ app:NSRunningApplication, on bounds:CGRect) -> Bool {
        let bundle=app.bundleIdentifier?.lowercased() ?? ""
        guard suites.contains(bundle) || browsers.contains(bundle),
              let windows=CGWindowListCopyWindowInfo([.optionOnScreenOnly,.excludeDesktopElements],
                                                     kCGNullWindowID) as? [[String:Any]] else { return false }
        for item in windows {
            guard (item[kCGWindowOwnerPID as String] as? Int32)==app.processIdentifier,
                  let layer=item[kCGWindowLayer as String] as? Int, layer >= 0,
                  let raw=item[kCGWindowBounds as String] as? NSDictionary,
                  let frame=CGRect(dictionaryRepresentation:raw),
                  bounds.contains(CGPoint(x:frame.midX,y:frame.midY)),
                  frame.width>=160, frame.height>=100,
                  (item[kCGWindowAlpha as String] as? Double ?? 1)>0 else { continue }
            // Inspect the front surface, never a slide deck behind another window.
            return matches(bundle:bundle,title:item[kCGWindowName as String] as? String ?? "",
                           elevated:layer>=Int(CGWindowLevelForKey(.mainMenuWindow)),
                           coversDisplay:abs(frame.minX-bounds.minX)<3 && abs(frame.minY-bounds.minY)<3 &&
                            abs(frame.width-bounds.width)<3 && abs(frame.height-bounds.height)<3)
        }
        return false
    }

    private var lastPID:pid_t?
    private var lastShow=false
    private var lastBounds=CGRect.null
    private var revision=0
    mutating func report(_ value:String, pid:pid_t, bounds:CGRect) -> String {
        let show=value=="slideshow"
        if lastPID != pid || lastShow != show || lastBounds != bounds {
            revision=revision%999999999+1
            lastPID=pid
            lastShow=show
            lastBounds=bounds
        }
        return "\(value):\(revision)"
    }
}
