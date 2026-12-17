import Foundation

private final class Stub: URLProtocol {
    static var poll = 0
    static var revoked = false
    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}
    override func startLoading() {
        let url = request.url!
        precondition(url.host == "aulama.org" && url.scheme == "https")
        var status = 200
        var data = [String:Any]()
        switch url.path {
        case "/anime/api/device/code":
            precondition(request.httpMethod == "POST")
            data = ["device_code":"stub", "user_code":"ABCD-EFGH","expires_in":120,"interval":1]
        case "/anime/api/device/token":
            Self.poll += 1
            if Self.poll == 1 { status = 202 } else { data = ["access_token":"stub"] }
        case "/anime/api/device/me":
            precondition(request.value(forHTTPHeaderField:"Authorization") == "Bearer stub")
            if Self.revoked { status = 401 }
            else { data = ["account":["uid":"test","email":"test@example.invalid","display_name":"Demo"]] }
        case "/anime/api/device/assist-proof":
            precondition(request.httpMethod == "POST" && request.value(forHTTPHeaderField:"Authorization") == "Bearer stub")
            data = ["ok":true,"key":String(repeating:"a",count:64)]
        case "/anime/api/device/session":
            precondition(request.httpMethod == "DELETE")
            Self.revoked = true
        default: fatalError()
        }
        let reply = HTTPURLResponse(url:url,statusCode:status,httpVersion:nil,headerFields:nil)!
        client!.urlProtocol(self,didReceive:reply,cacheStoragePolicy:.notAllowed)
        client!.urlProtocol(self,didLoad:try! JSONSerialization.data(withJSONObject:data))
        client!.urlProtocolDidFinishLoading(self)
    }
}

@main struct AccountCheck {
    static func main() async throws {
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [Stub.self]
        let api = Account(session:URLSession(configuration:config))
        let (token, account) = try await api.authorize(deviceID:"test") { url, code in
            precondition(url.absoluteString == "https://aulama.org/anime/#device-approve?code=ABCD-EFGH" && code == "ABCD-EFGH")
        }
        precondition(account == Identity(uid:"test",email:"test@example.invalid",name:"Demo"))
        let key = try await api.assistKey(token,challenge:Data(repeating:42,count:32))
        precondition(key == Data(repeating:97,count:64))
        await api.revoke(token)
        do {
            _ = try await api.verify(token)
            fatalError()
        } catch LoginError.expired { print("Device approval, pending, identity, revocation and 401 OK (stub)") }
    }
}
