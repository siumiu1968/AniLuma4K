import Foundation
import Security

struct Identity: Equatable {
    let uid: String
    let email: String
    let name: String
}

enum LoginError: Error {
    case invalid, expired, unavailable, throttled
}

private final class DirectLogin: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}

struct Account {
    let session: URLSession
    init(session: URLSession? = nil) {
        self.session = session ?? URLSession(configuration: .ephemeral, delegate: DirectLogin(), delegateQueue: nil)
    }

    private func request(_ path: String, body: [String:String]? = nil, token: String? = nil,
                         revoke: Bool = false) async throws -> (Int, [String:Any]) {
        var r = URLRequest(url: URL(string: "https://aulama.org/anime/api/device/" + path)!,
                           cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 12)
        if let token { r.setValue("Bearer " + token, forHTTPHeaderField: "Authorization") }
        if let body {
            r.httpMethod = "POST"
            r.setValue("application/json", forHTTPHeaderField: "Content-Type")
            r.httpBody = try JSONSerialization.data(withJSONObject: body)
        }
        if revoke { r.httpMethod = "DELETE" }
        let (data, response) = try await session.data(for: r)
        guard let http = response as? HTTPURLResponse else { throw LoginError.unavailable }
        if http.statusCode == 401 || http.statusCode == 410 { throw LoginError.expired }
        if http.statusCode == 429 { throw LoginError.throttled }
        guard (200...299).contains(http.statusCode) else { throw LoginError.unavailable }
        let json = try? JSONSerialization.jsonObject(with: data) as? [String:Any]
        return (http.statusCode, json ?? [:])
    }

    func verify(_ token: String) async throws -> Identity {
        let (_, json) = try await request("me", token: token)
        let user = json["account"] as? [String:Any] ?? json
        guard let uid = user["uid"] as? String, !uid.isEmpty,
              let email = user["email"] as? String, !email.isEmpty else { throw LoginError.invalid }
        let name = ["name","display_name","displayName","username"].compactMap { user[$0] as? String }
            .first { !$0.isEmpty } ?? email
        return Identity(uid:uid, email: email, name: name)
    }

    func authorize(deviceID: String, open: @MainActor (URL, String) -> Void) async throws -> (String, Identity) {
        let (_, json) = try await request("code", body: ["deviceId":deviceID, "deviceName":"AniLuma4K Mac", "appVersion":"0.2.0"])
        guard let device = json["device_code"] as? String, !device.isEmpty,
              let code = json["user_code"] as? String,
              code.range(of: "^[A-Za-z0-9]{4}-?[A-Za-z0-9]{4}$", options: .regularExpression) != nil,
              let url = URL(string: "https://aulama.org/anime/#device-approve?code=" + code)
        else { throw LoginError.invalid }
        let end = Date().addingTimeInterval(min(600, json["expires_in"] as? Double ?? 120))
        let interval = max(1,min(30,json["interval"] as? Double ?? 5))
        try Task.checkCancellation()
        await open(url, code)
        while Date() < end {
            try await Task.sleep(for: .seconds(interval))
            let (status, response) = try await request("token", body: ["device_code":device])
            if status == 202 { continue }
            guard let token = response["access_token"] as? String, !token.isEmpty else { throw LoginError.invalid }
            return (token, try await verify(token))
        }
        throw LoginError.expired
    }

    func assistKey(_ token: String, challenge: Data) async throws -> Data {
        let hex = challenge.map { String(format: "%02x",$0) }.joined()
        let (_, response) = try await request("assist-proof", body:["challenge":hex], token:token)
        guard response["ok"] as? Bool == true, let key = response["key"] as? String,
              key.count == 64, key.allSatisfy({ $0.isHexDigit }) else { throw LoginError.invalid }
        return Data(key.utf8)
    }

    func revoke(_ token: String) async {
        _ = try? await request("session", token: token, revoke: true)
    }
}

enum Vault {
    private static let query: [CFString:Any] = [
        kSecClass:kSecClassGenericPassword, kSecAttrService:"org.aulama.AniLuma4K",
        kSecAttrAccount:"Aulama ID", kSecAttrSynchronizable:false
    ]
    static func read() -> String? {
        var item = query
        item[kSecReturnData] = true
        var value: CFTypeRef?
        guard SecItemCopyMatching(item as CFDictionary, &value) == errSecSuccess, let data = value as? Data
        else { return nil }
        return String(data:data, encoding:.utf8)
    }
    @discardableResult static func save(_ value: String?) -> Bool {
        let deleted = SecItemDelete(query as CFDictionary)
        guard deleted == errSecSuccess || deleted == errSecItemNotFound else { return false }
        guard let value else { return true }
        var item = query
        item[kSecValueData] = Data(value.utf8)
        item[kSecAttrAccessible] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly
        return SecItemAdd(item as CFDictionary, nil) == errSecSuccess
    }
}
