import AppKit
import UniformTypeIdentifiers

@MainActor final class DesktopDiagnosticsMenu: NSObject, NSWindowDelegate {
    typealias Panel = @MainActor (NSSavePanel, NSPopUpButton, @escaping (URL?) -> Void) -> Void
    typealias Alert = @MainActor (NSAlert, @escaping (Bool) -> Void) -> Void

    private let store: DesktopLogStore
    private let panel: Panel
    private let alert: Alert?
    private var activeAlert: (dialog: NSAlert, completion: (Bool) -> Void)?
    private let detail = NSMenuItem(), export = NSMenuItem(), clear = NSMenuItem(), warning = NSMenuItem()

    init(store: DesktopLogStore, panel: @escaping Panel = { panel, _, finish in
        NSApp.activate(ignoringOtherApps: true)
        panel.begin { result in finish(result == .OK ? panel.url : nil) }
    }, alert: Alert? = nil) {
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
        dialog.icon = NSImage(systemSymbolName:"trash", accessibilityDescription:"清空日志")
        dialog.messageText = "清空诊断日志？"
        dialog.informativeText = "本机保存的诊断日志将被删除，无法恢复。已导出的文件会保留。"
        dialog.addButton(withTitle: "取消")
        dialog.addButton(withTitle: "清空").hasDestructiveAction = true
        busy(true)
        present(dialog) { [weak self] confirmed in
            guard let self else { return }
            guard confirmed else { self.busy(false); return }
            self.store.clearAll(confirmed: true) { result in
                DispatchQueue.main.async { self.finish(result, action: "清空") }
            }
        }
    }

    // A menu-bar app has no document window to host a sheet. Retain the
    // alert's standalone window until its own buttons or close action reply.
    private func present(_ dialog: NSAlert, completion: @escaping (Bool) -> Void) {
        activeAlert = (dialog, completion)
        dialog.layout()
        dialog.window.delegate = self
        for button in dialog.buttons {
            button.target = self
            button.action = #selector(answer(_:))
        }
        if let alert {
            alert(dialog) { [weak self, weak dialog] confirmed in
                guard let dialog else { return }
                self?.dismiss(dialog, confirmed: confirmed)
            }
            return
        }
        NSApp.activate(ignoringOtherApps: true)
        dialog.window.center()
        dialog.window.makeKeyAndOrderFront(nil)
    }

    @objc private func answer(_ sender: NSButton) {
        guard let dialog = activeAlert?.dialog else { return }
        dismiss(dialog, confirmed: dialog.buttons.count == 2 && sender === dialog.buttons[1])
    }

    func windowWillClose(_ notification: Notification) {
        guard let dialog = activeAlert?.dialog, notification.object as? NSWindow === dialog.window else { return }
        dismiss(dialog, confirmed: false)
    }

    private func dismiss(_ dialog: NSAlert, confirmed: Bool) {
        guard let current = activeAlert, current.dialog === dialog else { return }
        activeAlert = nil
        dialog.window.delegate = nil
        dialog.window.orderOut(nil)
        current.completion(confirmed)
    }

    private func busy(_ active: Bool) {
        clear.isEnabled = !active
        export.isEnabled = !active
    }

    private func finish(_ result: Result<Void, DesktopLogFailure>, action: String) {
        refresh()
        guard case .failure(let error) = result else { busy(false); return }
        let dialog = NSAlert()
        dialog.alertStyle = .warning
        dialog.messageText = "\(action)诊断日志失败"
        switch error {
        case .timeout: dialog.informativeText = "操作超时，请稍后重试。"
        case .busy: dialog.informativeText = "上一次导出仍在进行中，请稍后重试。"
        default: dialog.informativeText = "请检查磁盘空间与文件夹读写权限，然后重试。"
        }
        dialog.addButton(withTitle: "知道了")
        present(dialog) { [weak self] _ in self?.busy(false) }
    }
}
