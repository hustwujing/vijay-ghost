import AppKit
import UniformTypeIdentifiers

@MainActor final class DesktopDiagnosticsMenu: NSObject {
    typealias Panel = @MainActor (NSSavePanel, NSPopUpButton, @escaping (URL?) -> Void) -> Void
    typealias Alert = @MainActor (NSAlert) -> Bool

    private let store: DesktopLogStore
    private let panel: Panel
    private let alert: Alert
    private let detail = NSMenuItem(), export = NSMenuItem(), clear = NSMenuItem(), warning = NSMenuItem()

    init(store: DesktopLogStore, panel: @escaping Panel = { panel, _, finish in
        NSApp.activate(ignoringOtherApps: true)
        panel.begin { result in finish(result == .OK ? panel.url : nil) }
    }, alert: @escaping Alert = { alert in
        NSApp.activate(ignoringOtherApps: true)
        return alert.runModal() == .alertSecondButtonReturn
    }) {
        self.store = store
        self.panel = panel
        self.alert = alert
    }

    func install(in menu: NSMenu) {
        func add(_ item: NSMenuItem, _ title: String, _ symbol: String, _ action: Selector) {
            item.title = title
            item.image = NSImage(systemSymbolName: symbol, accessibilityDescription: nil)
            item.target = self
            item.action = action
            menu.addItem(item)
        }
        add(detail, "开启详细诊断（30 分钟）", "waveform.path.ecg", #selector(enableDetail))
        add(export, "导出诊断…", "square.and.arrow.up", #selector(save))
        add(clear, "清空诊断日志…", "trash", #selector(confirmClear))
        warning.isEnabled = false
        warning.title = "部分诊断记录未保存，请检查磁盘空间和权限"
        menu.addItem(warning)
        refresh()
    }

    func refresh() {
        detail.state = store.detailEnabled ? .on : .off
        warning.isHidden = store.dropped == 0
    }

    @objc private func enableDetail() {
        store.enableDetail()
        refresh()
    }

    @objc private func save() {
        let dialog = NSSavePanel()
        dialog.nameFieldStringValue = "Vijay-Ghost-Diagnostics.zip"
        dialog.allowedContentTypes = [.zip]
        dialog.title = "导出诊断"
        dialog.prompt = "导出"
        let scope = NSPopUpButton()
        scope.addItems(withTitles: ["最近一次会话", "最近 24 小时"])
        let accessory = NSStackView(views: [NSTextField(labelWithString: "导出范围"), scope])
        accessory.orientation = .horizontal
        accessory.edgeInsets = NSEdgeInsets(top: 8, left: 16, bottom: 8, right: 16)
        accessory.setFrameSize(accessory.fittingSize)
        dialog.accessoryView = accessory
        busy(true)
        panel(dialog, scope) { [self] url in
            guard let url else { busy(false); return }
            DesktopLogExporter(store: store).export(to: url, scope: scope.indexOfSelectedItem == 0 ? .latestSession : .lastDay) {
                result in DispatchQueue.main.async { self.finish(result, action: "导出") }
            }
        }
    }

    @objc private func confirmClear() {
        let dialog = NSAlert()
        dialog.messageText = "清空诊断日志？"
        dialog.informativeText = "本机保存的诊断日志将被删除，无法恢复。已导出的文件会保留。"
        dialog.addButton(withTitle: "取消")
        dialog.addButton(withTitle: "清空").hasDestructiveAction = true
        guard alert(dialog) else { return }
        busy(true)
        store.clearAll(confirmed: true) { result in
            DispatchQueue.main.async { self.finish(result, action: "清空") }
        }
    }

    private func busy(_ active: Bool) {
        clear.isEnabled = !active
        export.isEnabled = !active
    }

    private func finish(_ result: Result<Void, DesktopLogFailure>, action: String) {
        busy(false)
        refresh()
        guard case .failure(let error) = result else { return }
        let dialog = NSAlert()
        dialog.messageText = "\(action)诊断日志失败"
        dialog.informativeText = error == .timeout ? "操作超时，请稍后重试。"
            : "请检查磁盘空间与文件夹读写权限，然后重试。"
        dialog.addButton(withTitle: "知道了")
        _ = alert(dialog)
    }
}
