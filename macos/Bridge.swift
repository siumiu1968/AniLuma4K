import Foundation
import Network
import CryptoKit
import Security

private func sha(_ data: Data) -> Data { Data(SHA256.hash(data: data)) }
private func randomBytes() -> Data { Data((0..<32).map { _ in UInt8.random(in: 0...255) }) }
private func equal(_ a: Data, _ b: Data) -> Bool {
    guard a.count == b.count else { return false }
    return zip(a,b).reduce(UInt8(0)) { $0 | ($1.0 ^ $1.1) } == 0
}

private enum LinkError: Error { case identity }

// Generate key material through pipes, without temporary files.
private func openssl(_ args: [String], input: Data = Data(), password: String = "") throws -> Data {
    let p = Process(), source = Pipe(), result = Pipe()
    p.executableURL = URL(fileURLWithPath: "/usr/bin/openssl")
    p.environment = ["PACKAGE":password]
    p.arguments = args
    p.standardInput = source
    p.standardOutput = result
    p.standardError = FileHandle.nullDevice
    try p.run()
    try source.fileHandleForWriting.write(contentsOf: input)
    try source.fileHandleForWriting.close()
    let data = try result.fileHandleForReading.readToEnd() ?? Data()
    p.waitUntilExit()
    guard p.terminationStatus == 0, !data.isEmpty else { throw LinkError.identity }
    return data
}

// A stable TLS identity lets the TV pin exactly this Mac across restarts.
// Keep its private key and account-scoped TV approvals together in Keychain.
private struct PairingStore: Codable {
    let container: Data
    let password: String
    var trusted = [Data]()

    #if BRIDGE_TEST
    static var file: URL? { ProcessInfo.processInfo.environment["TEST_PAIR_STORE"].map { URL(fileURLWithPath:$0) } }
    #else
    static var query: [CFString:Any] {
        [kSecClass:kSecClassGenericPassword, kSecAttrService:"org.aulama.AniLuma4K",
         kSecAttrAccount:"Local pairing", kSecAttrSynchronizable:false]
    }
    #endif

    static func load() throws -> Self {
        #if BRIDGE_TEST
        if let file, FileManager.default.fileExists(atPath:file.path) {
            return try JSONDecoder().decode(Self.self,from:Data(contentsOf:file))
        }
        #else
        var request = query
        request[kSecReturnData] = true
        var item: CFTypeRef?
        let status = SecItemCopyMatching(request as CFDictionary, &item)
        if status == errSecSuccess, let data = item as? Data {
            return try JSONDecoder().decode(Self.self,from:data)
        }
        guard status == errSecItemNotFound else { throw LinkError.identity }
        #endif
        let pem = try openssl(["req","-x509","-newkey","rsa:2048","-sha256","-nodes",
                               "-keyout","/dev/stdout","-subj","/CN=AniLuma4K","-days","3650"])
        let password = UUID().uuidString
        let container = try openssl(["pkcs12","-export","-passout","env:PACKAGE"],input:pem,password:password)
        let store = Self(container:container,password:password)
        try store.save()
        return store
    }

    func save() throws {
        let encoded = try JSONEncoder().encode(self)
        #if BRIDGE_TEST
        if let file = Self.file { try encoded.write(to:file,options:.atomic) }
        #else
        let updates = [kSecValueData:encoded] as CFDictionary
        let status = SecItemUpdate(Self.query as CFDictionary,updates)
        if status == errSecSuccess { return }
        guard status == errSecItemNotFound else { throw LinkError.identity }
        var insert = Self.query
        insert[kSecValueData] = encoded
        insert[kSecAttrAccessible] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly
        guard SecItemAdd(insert as CFDictionary,nil) == errSecSuccess else { throw LinkError.identity }
        #endif
    }
}

private func makeIdentity(_ store: PairingStore) throws -> (sec_identity_t, Data) {
    let password = store.password, container = store.container
    let options: [CFString:Any] = [kSecImportExportPassphrase: password, kSecImportToMemoryOnly: true]
    var result: CFArray?
    guard SecPKCS12Import(container as CFData, options as CFDictionary, &result) == errSecSuccess,
          let row = (result as? [[String:Any]])?.first,
          let object = row[kSecImportItemIdentity as String] else { throw LinkError.identity }
    let identity = object as! SecIdentity
    var cert: SecCertificate?
    guard SecIdentityCopyCertificate(identity, &cert) == errSecSuccess,
          let cert, let local = sec_identity_create(identity) else { throw LinkError.identity }
    return (local, sha(SecCertificateCopyData(cert) as Data))
}

enum LinkState: Equatable {
    case starting, waiting, enterCode(Int), paired, rendering, failed
}

// All mutable connection state lives on one queue. Blocking pipe I/O runs
// separately so an encode under back pressure cannot block stop or re-pair.
final class Bridge: @unchecked Sendable {
    private let queue = DispatchQueue(label: "org.aulama.aniluma.link")
    private let resources: URL
    private let assistKey: (Data) async throws -> Data
    private let notify: (LinkState) -> Void
    private var listener: NWListener?
    private var fingerprint = Data()
    private var ticket: Data?
    private var pending: NWConnection?
    private let owner: String
    private var approval: ((String) -> Void)?
    private var store: PairingStore?
    private var ticketOwner: Data?
    private var lease: DispatchWorkItem?
    private var authentication: Task<Void,Never>?
    private var connections = [ObjectIdentifier:NWConnection]()
    private var active: NWConnection?
    private var worker: Process?
    private var activity: NSObjectProtocol?
    private var stopped = false

    init(contents: URL, owner: String, assistKey: @escaping (Data) async throws -> Data, notify: @escaping (LinkState) -> Void) {
        resources = contents
        self.owner = owner
        self.assistKey = assistKey
        self.notify = notify
    }

    func start() {
        queue.async {
            do { try self.listen() }
            catch { self.notify(.failed) }
        }
    }
    func stop() {
        queue.async {
            self.stopped = true
            self.listener?.cancel()
            self.listener = nil
            self.ticket = nil
            for peer in Array(self.connections.values) { self.drop(peer) }
        }
    }

    private func listen() throws {
        let identityStore = try PairingStore.load()
        let (identity, digest) = try makeIdentity(identityStore)
        store = identityStore
        fingerprint = digest
        let tls = NWProtocolTLS.Options()
        sec_protocol_options_set_local_identity(tls.securityProtocolOptions, identity)
        sec_protocol_options_set_min_tls_protocol_version(tls.securityProtocolOptions, .TLSv13)
        let tcp = NWProtocolTCP.Options()
        tcp.noDelay = true
        let options = NWParameters(tls: tls, tcp: tcp)
        options.acceptLocalOnly = true
        #if BRIDGE_TEST
        options.requiredInterfaceType = .loopback
        options.requiredLocalEndpoint = .hostPort(host: "127.0.0.1", port: .any)
        #else
        options.prohibitedInterfaceTypes = [.cellular, .loopback]
        #endif
        let server = try NWListener(using: options)
        listener = server
        let service = "AniLuma4K-" + digest.map { String(format: "%02x",$0) }.joined().prefix(48)
        #if !BRIDGE_TEST
        server.service = .init(name: String(service), type: "_aniluma._tcp")
        #endif
        server.stateUpdateHandler = { [weak self, weak server] state in
            guard let self, !self.stopped, let server else { return }
            switch state {
            case .ready:
                #if BRIDGE_TEST
                print(server.port!.rawValue, service)
                fflush(stdout)
                #endif
                self.notify(.waiting)
            case .failed, .waiting:
                self.stop()
                self.notify(.failed)
            default: break
            }
        }
        server.newConnectionHandler = { [weak self] peer in
            guard let self, !self.stopped, self.connections.count < 4 else { peer.cancel(); return }
            self.connections[ObjectIdentifier(peer)] = peer
            peer.stateUpdateHandler = { [weak self, weak peer] state in
                guard let self, let peer else { return }
                switch state {
                case .ready:
                    #if !BRIDGE_TEST
                    guard let path = peer.currentPath,
                          path.usesInterfaceType(.wifi) || path.usesInterfaceType(.wiredEthernet)
                    else { self.drop(peer); return }
                    #endif
                    self.receive(peer, count: 1) { op in
                        guard let kind = op.first, (2...5).contains(kind) else { self.drop(peer); return }
                        self.pair(peer,operation:kind)
                    }
                case .failed, .cancelled: self.drop(peer)
                default: break
                }
            }
            peer.start(queue: self.queue)
            self.queue.asyncAfter(deadline: .now()+8) { [weak self, weak peer] in
                guard let self, let peer, peer !== self.pending, peer !== self.active else { return }
                self.drop(peer)
            }
        }
        server.start(queue: queue)
    }

    private func drop(_ peer: NWConnection) {
        guard connections.removeValue(forKey: ObjectIdentifier(peer)) != nil else { return }
        if peer === pending {
            authentication?.cancel()
            authentication = nil
            approval = nil
            pending = nil
        }
        if peer === active {
            lease?.cancel()
            lease = nil
            active = nil
            if worker?.isRunning == true { worker?.terminate() }
            worker = nil
            if let activity { ProcessInfo.processInfo.endActivity(activity) }
            activity = nil
        }
        peer.cancel()
        if !stopped && pending == nil && active == nil { notify(ticket == nil ? .waiting : .paired) }
    }

    private func receive(_ peer: NWConnection, count: Int, then: @escaping (Data) -> Void) {
        peer.receive(minimumIncompleteLength: count, maximumLength: count) { data, _, _, error in
            guard self.connections[ObjectIdentifier(peer)] != nil else { return }
            guard error == nil, let data, data.count == count else { self.drop(peer); return }
            then(data)
        }
    }

    private func send(_ peer: NWConnection, _ data: Data, then: @escaping () -> Void) {
        peer.send(content: data, completion: .contentProcessed { error in
            if error != nil { self.drop(peer) }
            else if self.connections[ObjectIdentifier(peer)] != nil { then() }
        })
    }

    // Each signed-in device gets a fresh account-bound key from Aulama.
    // The key and the login credentials never cross the LAN. Bind both
    // directional proofs to this TLS identity and a nonce from each side.
    private func pair(_ peer: NWConnection, operation: UInt8) {
        // 3 is manual enrollment, 4 is automatic, 2 opens a video channel.
        // 5 renews an active stream. Paused and long-running streams must
        // keep proving both logins, even when no new video is requested.
        guard pending == nil else { drop(peer); return }
        if operation == 5 && active == nil { drop(peer); return }
        if operation == 2 || operation == 5 {
            guard ticket != nil else { drop(peer); return }
        } else if active != nil { drop(peer); return }
        pending = peer
        queue.asyncAfter(deadline: .now()+26) { [weak self, weak peer] in
            if let self, let peer, self.pending === peer, self.approval == nil { self.drop(peer) }
        }
        receive(peer, count: 32) { client in
            let nonce = randomBytes()
            let challenge = sha(Data([operation]) + self.fingerprint + nonce + client)
            self.send(peer, nonce) {
                self.receive(peer, count: 32) { proof in
                    self.authentication = Task {
                        let key = try? await self.assistKey(challenge)
                        self.queue.async {
                            guard self.pending === peer else { return }
                            guard let key, key.count == 64 else { self.drop(peer); return }
                            let auth = SymmetricKey(data: key)
                            guard HMAC<SHA256>.isValidAuthenticationCode(proof,
                                authenticating: Data([1]) + challenge, using: auth)
                            else { self.drop(peer); return }
                            let reply = HMAC<SHA256>.authenticationCode(for: Data([2]) + challenge, using: auth)
                            self.send(peer, Data(reply)) {
                                self.identify(peer, challenge:challenge, key:auth, operation:operation)
                            }
                        }
                    }
                }
            }
        }
    }

    // The TV proves possession of its Android Keystore signing key on
    // every connection. Only a digest scoped to this account is retained.
    private func identify(_ peer: NWConnection, challenge: Data, key: SymmetricKey, operation: UInt8) {
        receive(peer,count:91) { der in
            guard let publicKey = try? P256.Signing.PublicKey(derRepresentation:der)
            else { self.drop(peer); return }
            self.receive(peer,count:1) { length in
                let size = Int(length.first!)
                guard (8...72).contains(size) else { self.drop(peer); return }
                self.receive(peer,count:size) { bytes in
                    guard let signature = try? P256.Signing.ECDSASignature(derRepresentation:bytes),
                          publicKey.isValidSignature(signature, for:challenge)
                    else { self.drop(peer); return }
                    let tag = sha(Data(self.owner.utf8) + der)
                    switch operation {
                    case 2, 5:
                        guard tag == self.ticketOwner else { self.drop(peer); return }
                        self.play(peer, renew:operation == 5)
                    case 4:
                        guard self.store?.trusted.contains(tag) == true else { self.drop(peer); return }
                        self.grant(peer,tag:tag)
                    default:
                        self.send(peer,Data([1])) {
                            self.ask(peer,tag:tag,key:key,challenge:challenge + der)
                        }
                    }
                }
            }
        }
    }

    private func ask(_ peer: NWConnection, tag: Data, key: SymmetricKey, challenge: Data) {
        var attempts = 3
        var checking = false
        approval = { [weak self, weak peer] input in
            guard let self, let peer, self.pending === peer, !checking,
                  input.utf8.count == 6, input.utf8.allSatisfy({ (48...57).contains($0) }) else { return }
            checking = true
            let proof = HMAC<SHA256>.authenticationCode(for:Data([3]) + challenge + Data(input.utf8),using:key)
            self.send(peer,Data(proof)) {}
        }
        // Reading while the prompt is visible catches cancellation on TV.
        func awaitResult() {
            receive(peer,count:1) { result in
                guard checking else { self.drop(peer); return }
                if result.first == 1 {
                    self.approval = nil
                    self.grant(peer,tag:tag)
                } else {
                    attempts -= 1
                    checking = false
                    if attempts == 0 { self.drop(peer) }
                    else {
                        self.notify(.enterCode(attempts))
                        awaitResult()
                    }
                }
            }
        }
        notify(.enterCode(attempts))
        awaitResult()
        queue.asyncAfter(deadline:.now()+90) { [weak self, weak peer] in
            if let self, let peer, self.pending === peer { self.drop(peer) }
        }
    }

    func confirm(_ input: String) {
        queue.async { self.approval?(input) }
    }

    private func grant(_ peer: NWConnection, tag: Data) {
        guard var state = store else { drop(peer); return }
        if !state.trusted.contains(tag) {
            state.trusted.append(tag)
            do { try state.save() } catch { drop(peer); return }
            store = state
        }
        let ticket = randomBytes()
        send(peer,ticket) {
            self.ticketOwner = tag
            self.ticket = ticket
            self.drop(peer)
        }
    }

    private func play(_ peer: NWConnection, renew: Bool) {
        receive(peer, count: 32) { key in
            guard let ticket = self.ticket, equal(key,ticket), self.pending === peer else { self.drop(peer); return }
            self.authentication = nil
            if renew {
                guard let active = self.active else { self.drop(peer); return }
                self.renewLease(active)
                self.send(peer,Data([1])) { self.drop(peer) }
            } else {
                self.send(peer,Data([1])) {
                    self.pending = nil
                    self.render(peer)
                }
            }
        }
    }

    private func renewLease(_ peer: NWConnection) {
        lease?.cancel()
        let expiry = DispatchWorkItem { [weak self, weak peer] in
            guard let self, let peer, self.active === peer else { return }
            self.ticket = nil
            self.ticketOwner = nil
            self.drop(peer)
        }
        lease = expiry
        queue.asyncAfter(deadline:.now()+90, execute:expiry)
    }

    private func render(_ peer: NWConnection) {
        if let old = self.active { self.drop(old) }
        self.active = peer
        renewLease(peer)
        let process = Process(), input = Pipe(), output = Pipe()
        process.executableURL = self.resources.appendingPathComponent("MacOS/RenderPQ")
        process.currentDirectoryURL = self.resources.appendingPathComponent("Resources")
        process.arguments = ["--tv"]
        process.standardInput = input
        process.standardOutput = output
        process.standardError = FileHandle.nullDevice
        do { try process.run() } catch { self.drop(peer); return }
        self.worker = process
        self.activity = ProcessInfo.processInfo.beginActivity(options: [.idleSystemSleepDisabled],
                                                               reason: "AniLuma4K")
        self.upload(peer, input.fileHandleForWriting)
        self.download(peer, output.fileHandleForReading, first: true)
    }

    private func upload(_ peer: NWConnection, _ pipe: FileHandle) {
        peer.receive(minimumIncompleteLength: 1, maximumLength: 65536) { data, _, done, error in
            guard self.active === peer else { return }
            guard error == nil, let data, !data.isEmpty else { self.drop(peer); return }
            DispatchQueue.global(qos: .userInitiated).async {
                do {
                    try pipe.write(contentsOf: data)
                    self.queue.async {
                        if done { self.drop(peer) }
                        else if self.active === peer { self.upload(peer, pipe) }
                    }
                } catch { self.queue.async { self.drop(peer) } }
            }
        }
    }

    private func download(_ peer: NWConnection, _ pipe: FileHandle, first: Bool) {
        DispatchQueue.global(qos: .userInitiated).async {
            let bytes = try? pipe.read(upToCount: 65536)
            self.queue.async {
                guard self.active === peer else { return }
                guard let bytes, !bytes.isEmpty else { self.drop(peer); return }
                if first { self.notify(.rendering) }
                self.send(peer, bytes) { self.download(peer, pipe, first: false) }
            }
        }
    }
}
