import Foundation

@main struct TestPermissions {
    static func main() {
        let none = Permissions(screen:false, accessibility:false)
        let screen = Permissions(screen:true, accessibility:false)
        let ax = Permissions(screen:false, accessibility:true)
        let both = Permissions(screen:true, accessibility:true)
        for current in [none, screen, ax, both] {
            precondition(Permissions.decode(current.code) == current)
            for fresh in [nil, none, screen, ax, both] {
                let text = current.notice(fresh:fresh) ?? ""
                precondition(text.isEmpty == (current == both))
                precondition(text.contains("录屏权限") == !current.screen)
                precondition(text.contains("辅助功能权限") == !current.accessibility)
                precondition(text.contains("重启") == ((!current.screen && fresh?.screen == true)
                    || (!current.accessibility && fresh?.accessibility == true)))
                let view = current.notice(fresh:fresh, control:false)
                precondition((view == nil) == current.screen)
                precondition(view?.contains("辅助功能") != true)
            }
        }
        precondition(Permissions.decode(1) == nil && Permissions.decode(0) == nil)
        print("20 permission combinations and failure cases passed")
    }
}
