import Foundation
@main struct LinkCheck {
    static var bridge: Bridge!
    static func main() {
        signal(SIGPIPE, SIG_IGN)
        bridge = Bridge(contents: URL(fileURLWithPath: CommandLine.arguments[1]), owner:ProcessInfo.processInfo.environment["TEST_OWNER"] ?? "test", assistKey: { challenge in
            Data(challenge.map { String(format:"%02x",$0) }.joined().utf8)
        }) {
            if case .enterCode(let attempts) = $0 {
                if CommandLine.arguments.contains("--manual") {
                    print("pin",attempts)
                    fflush(stdout)
                    DispatchQueue.global().async { bridge.confirm(readLine() ?? "") }
                } else { bridge.confirm("012345") }
            }
            if case .failed = $0 { exit(2) }
        }
        bridge.start()
        dispatchMain()
    }
}
