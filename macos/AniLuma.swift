import SwiftUI

enum Language: String, CaseIterable {
    case cantonese = "廣東話", traditional = "繁體中文", simplified = "简体中文"
    func text(_ hk: String, _ tw: String, _ cn: String) -> String {
        switch self {
        case .cantonese: hk
        case .traditional: tw
        case .simplified: cn
        }
    }
    var stop: String { text("停止協作","停止協作","停止协作") }
}

enum Notice {
    case save, expired, throttled, verification, remove, network, stopped
    func text(_ language: Language) -> String {
        let t = language.text
        switch self {
        case .save: return t("儲存唔到登入資料，下次請重新登入。","無法儲存登入資料，下次請重新登入。","无法保存登录信息，下次请重新登录。")
        case .expired: return t("登入已過期，請重新登入。","登入已過期，請重新登入。","登录已过期，请重新登录。")
        case .throttled: return t("試咗太多次，請稍後再登入。","嘗試次數過多，請稍後再登入。","尝试次数过多，请稍后再登录。")
        case .verification: return t("驗證唔到 Aulama ID，請檢查網絡再試。","無法驗證 Aulama ID，請檢查網路後再試。","无法验证 Aulama ID，请检查网络后重试。")
        case .remove: return t("請喺「鑰匙圈存取」移除 AniLuma4K 登入資料。","請在「鑰匙圈存取」移除 AniLuma4K 登入資料。","请在「钥匙串访问」中移除 AniLuma4K 登录信息。")
        case .network: return t("開唔到協作，請檢查本機網絡權限。","無法開啟協作，請檢查區域網路權限。","无法开启协作，请检查本地网络权限。")
        case .stopped: return t("驗證唔到 Aulama ID，協作已停止。","無法驗證 Aulama ID，協作已停止。","无法验证 Aulama ID，协作已停止。")
        }
    }
}

@MainActor final class Model: ObservableObject {
    @Published var user: Identity?
    @Published var status: LinkState?
    @Published var busy = false
    @Published var code: String?
    @Published var message: Notice?
    @Published var language = Language(rawValue: UserDefaults.standard.string(forKey:"language") ?? "") ?? .cantonese {
        didSet { UserDefaults.standard.set(language.rawValue,forKey:"language") }
    }
    private var token: String?
    private var bridge: Bridge?
    private var task: Task<Void,Never>?
    private let api = Account()
    private var generation = 0
    private var started = false

    func restore() {
        guard !started else { return }
        started = true
        if let saved = Vault.read() { login(saved) }
    }

    func login(_ saved: String? = nil) {
        guard !busy else { return }
        message = nil
        busy = true
        task = Task {
            do {
                if let saved {
                    let account = try await api.verify(saved)
                    try Task.checkCancellation()
                    token = saved
                    user = account
                } else {
                    let device = UserDefaults.standard.string(forKey:"install") ?? UUID().uuidString
                    UserDefaults.standard.set(device,forKey:"install")
                    let (key, account) = try await api.authorize(deviceID: device) { url, value in
                        guard !Task.isCancelled else { return }
                        self.code = value
                        NSWorkspace.shared.open(url)
                    }
                    try Task.checkCancellation()
                    token = key
                    user = account
                    if !Vault.save(key) { message = .save }
                }
            } catch {
                if Task.isCancelled { return }
                switch error {
                case LoginError.expired:
                    Vault.save(nil)
                    message = .expired
                case LoginError.throttled: message = .throttled
                default: message = .verification
                }
            }
            code = nil
            busy = false
            if user != nil { start() }
        }
    }
    func cancel() {
        task?.cancel()
        busy = false
        code = nil
    }
    func logout() {
        cancel()
        stop()
        if let token { Task { await api.revoke(token) } }
        token = nil
        user = nil
        message = Vault.save(nil) ? nil : .remove
    }

    func start() {
        guard status == nil, let user, let token else { return }
        generation += 1
        let version = generation
        let assist = Bridge(contents: Bundle.main.bundleURL.appendingPathComponent("Contents"),
                            owner:user.uid, assistKey: { [api] in try await api.assistKey(token, challenge:$0) }) { [weak self] next in
            Task { @MainActor in
                guard let self, self.generation == version else { return }
                if next == .failed {
                    self.stop()
                    self.message = .network
                    return
                }
                self.status = next
                if next == .enterCode(3) {
                    NSApp.windows.first { $0.title == "AniLuma4K" }?.orderFrontRegardless()
                    NSApp.requestUserAttention(.informationalRequest)
                }
            }
        }
        message = nil
        status = .starting
        bridge = assist
        task = Task {
            while !Task.isCancelled {
                do {
                    let current = try await api.verify(token)
                    guard !Task.isCancelled, version == generation else { return }
                    guard current.uid == user.uid else { throw LoginError.expired }
                    if current != self.user { self.user = current }
                    if version == generation && !Task.isCancelled && !self.listening {
                        self.listening = true
                        assist.start()
                    }
                    try await Task.sleep(for: .seconds(60))
                } catch {
                    guard !Task.isCancelled, version == generation else { return }
                    if case LoginError.expired = error { self.logout() } else { self.stop() }
                    self.message = .stopped
                    return
                }
            }
        }
    }
    private var listening = false
    func stop() {
        generation += 1
        task?.cancel()
        bridge?.stop()
        bridge = nil
        listening = false
        status = nil
    }

    func confirm(_ digits: String) {
        guard digits.count == 6 else { return }
        bridge?.confirm(digits)
    }
    var title: String {
        let t = language.text
        switch status {
        case .none: return user == nil ? t("喺電視睇 4K HDR","在電視上觀看 4K HDR","在电视上观看 4K HDR") :
            t("Mac 協作已關閉","Mac 協作已關閉","Mac 协作已关闭")
        case .starting: return t("開緊協作","正在開啟協作","正在开启协作")
        case .waiting: return t("等緊電視連線","等待電視連線","等待电视连接")
        case .enterCode: return t("輸入電視上嘅配對碼","輸入電視上的配對碼","输入电视上的配对码")
        case .paired: return t("等緊電視播片","等待電視播放","等待电视播放")
        case .rendering: return t("處理緊 4K HDR","正在處理 4K HDR","正在处理 4K HDR")
        case .failed: return t("連接唔到電視","無法連接電視","无法连接电视")
        }
    }
}

struct Panel: View {
    @ObservedObject var model: Model
    @State private var digits = ""
    @FocusState private var entering: Bool

    private func submit() {
        model.confirm(digits)
        digits = ""
    }

    var body: some View {
        let t = model.language.text
        VStack(alignment:.leading, spacing:18) {
            if let user = model.user {
                HStack {
                    Text(user.name).fontWeight(.medium).lineLimit(1).help(user.email)
                    Spacer()
                    Button(t("登出","登出","退出登录")) { model.logout() }.buttonStyle(.plain).foregroundStyle(.secondary)
                }
                Divider()
            }
            VStack(alignment:.leading, spacing:8) {
                Text(model.title).font(.title2.weight(.semibold))
                if let code = model.code {
                    Text(code).font(.title.monospaced().weight(.medium))
                    Text(t("請喺瀏覽器核對登入碼，再確認登入。","請在瀏覽器核對登入碼，再確認登入。","请在浏览器核对登录码，再确认登录。")).foregroundStyle(.secondary)
                } else if model.user == nil {
                    Text(t("用同一個 Aulama ID 登入 Mac 同電視。Mac 會將支援嘅 1080p 影片升頻，再傳返電視。",
                           "請在 Mac 和電視登入同一個 Aulama ID。Mac 會將支援的 1080p 影片升頻，再傳回電視。",
                           "请在 Mac 和电视登录同一个 Aulama ID。Mac 会将兼容的 1080p 视频转为 4K HDR，再传回电视。")).foregroundStyle(.secondary)
                } else {
                    switch model.status {
                    case .enterCode(let remaining):
                        HStack(spacing:16) {
                            TextField(t("六位數字","六位數字","六位数字"),text:$digits)
                                .textFieldStyle(.plain).font(.title2.monospacedDigit())
                                .focused($entering).onSubmit(submit)
                                .padding(.vertical,6)
                                .overlay(alignment:.bottom) { Rectangle().fill(entering ? Color.indigo : .secondary).frame(height:2) }
                                .onChange(of:digits) { _, value in
                                    digits = String(value.filter { "0123456789".contains($0) }.prefix(6))
                                }
                                .onAppear { entering = true }
                                .onDisappear { digits = "" }
                            Button(t("配對","配對","配对"), action:submit)
                                .buttonStyle(.borderedProminent).disabled(digits.count != 6)
                        }
                        if remaining < 3 {
                            Text(t("配對碼唔啱，仲可以試 \(remaining) 次。","配對碼錯誤，還可嘗試 \(remaining) 次。","配对码错误，还可尝试 \(remaining) 次。"))
                                .foregroundStyle(.red)
                        } else {
                            Text(t("呢部電視只需要配對一次。","這部電視只需配對一次。","这台电视只需配对一次。")).foregroundStyle(.secondary)
                        }
                    case .paired: Text(t("已配對。播支援嘅影片時，電視會自動連線。","已配對。播放支援的影片時，電視會自動連線。","已配对。播放兼容的视频时，电视会自动连接。"))
                    case .waiting:
                        Text(t("第一次喺電視嘅「4K」揀「Mac 4K HDR」。配對後，播支援嘅影片會自動連線。",
                               "首次請在電視的「4K」選擇「Mac 4K HDR」。配對後，播放支援的影片時會自動連線。",
                               "首次请在电视的「4K」选择「Mac 4K HDR」。配对后，播放兼容的视频时会自动连接。"))
                    case .rendering: Text("3840 × 2160　HEVC Main10　PQ").monospacedDigit()
                    default: Text(t("請將電視同 Mac 連接到同一個 Wi-Fi 或有線網絡。","請將電視和 Mac 連接到同一個區域網路。","请将电视和 Mac 连接到同一个局域网。"))
                    }
                }
            }.fixedSize(horizontal:false,vertical:true)
            if let message = model.message { Text(message.text(model.language)).foregroundStyle(.secondary).fixedSize(horizontal:false,vertical:true) }
            HStack {
                if model.user == nil {
                    if model.busy {
                        ProgressView().controlSize(.small)
                        Button("取消") { model.cancel() }
                    } else {
                        Button(t("登入 Aulama ID","登入 Aulama ID","登录 Aulama ID")) { model.login() }.buttonStyle(.borderedProminent)
                    }
                } else if model.status == nil {
                    Button(t("開啟 Mac 協作","開啟 Mac 協作","开启 Mac 协作")) { model.start() }.buttonStyle(.borderedProminent)
                } else {
                    Button(model.language.stop) { model.stop() }
                }
                Spacer()
                Picker(t("語言","語言","语言"),selection:$model.language) {
                    ForEach(Language.allCases,id:\.self) { value in
                        Text(value.rawValue).tag(value)
                    }
                }.labelsHidden().pickerStyle(.menu).fixedSize().controlSize(.regular)
            }.controlSize(.large)
        }
        .padding(24).frame(width:400, alignment:.leading)
        .tint(Color(red:0.34,green:0.30,blue:0.78))
    }
}

@main struct AniLuma: App {
    @StateObject private var model = Model()
    init() { signal(SIGPIPE, SIG_IGN) }
    var body: some Scene {
        Window("AniLuma4K",id:"panel") {
            Panel(model:model).onAppear { model.restore() }
        }.windowResizability(.contentSize)
        MenuBarExtra("AniLuma4K",systemImage:model.status == .rendering ? "play.tv.fill" : "play.tv") {
            ShowWindow(title:model.title)
            if model.status != nil { Button(model.language.stop) { model.stop() } }
            Divider()
            Button(model.language.text("結束 AniLuma4K","結束 AniLuma4K","退出 AniLuma4K")) {
                model.stop()
                NSApplication.shared.terminate(nil)
            }
        }
    }
}

private struct ShowWindow: View {
    let title: String
    @Environment(\.openWindow) private var openWindow
    var body: some View {
        Button(title) {
            openWindow(id:"panel")
            NSApp.activate(ignoringOtherApps:true)
        }
    }
}
