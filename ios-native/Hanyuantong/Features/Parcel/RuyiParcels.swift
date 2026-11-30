import Foundation
import Combine
import UIKit
import ImageIO

struct RuyiParcel: Codable, Identifiable {
    let number: String
    let pending: Bool
    var code: String?
    let carrier: String?
    let station: String?
    let address: String?
    let arrival: String?
    let observed: Date
    var id: String { number }
    func merging(_ other: Self) -> Self {
        let first = observed >= other.observed ? self : other
        let second = observed >= other.observed ? other : self
        return .init(number: number, pending: first.pending, code: first.code ?? second.code,
                     carrier: first.carrier ?? second.carrier, station: first.station ?? second.station,
                     address: first.address ?? second.address, arrival: first.arrival ?? second.arrival, observed: first.observed)
    }
}
@MainActor final class RuyiParcels: ObservableObject {
    struct Failure: LocalizedError {
        let text: String
        init(_ text: String) { self.text = text }
        var errorDescription: String? { text }
    }
    private struct Expired: Error {}
    struct Detail: Codable {
        let code: String?
        let status: String?
        let trace: [String]
        let observed: Date
    }
    @Published private(set) var details: [String: Detail] = [:]
    private struct Session: Codable {
        let token: String
        let grant: UUID
        var snapshots: [String: [RuyiParcel]] = [:]
        var taken: Set<String> = []
        var details: [String: Detail]?
    }
    private let member = "https://mec.yto.net.cn"
    private let station = "https://yizhan.mamayz.com:49197/opYZAppPackage/rypackage/"
    private let filename = "parcel-ruyi"
    @Published private(set) var records: [RuyiParcel] = []
    @Published private(set) var taken: Set<String> = []
    @Published private(set) var connected = false
    @Published var notice = ""
    @Published private(set) var events: [String] = []
    func log(_ operation: String, success: Bool) {
        events = Array((events + [operation + (success ? " 操作完成" : " 操作异常")]).suffix(50))
    }
    private func read() throws -> Session? { try ProtectedStorage().read(filename, as: Session.self) }
    private func present(_ s: Session?) {
        connected = s != nil
        taken = s?.taken ?? []
        var merged: [String: RuyiParcel] = [:]
        for item in (s?.snapshots["station"] ?? []) + (s?.snapshots["cabinet"] ?? []) {
            merged[item.id] = merged[item.id]?.merging(item) ?? item
        }
        details = (s?.details ?? [:]).filter { merged[$0.key] != nil }
        for (number, item) in details where merged[number]?.code == nil { merged[number]?.code = item.code }
        records = merged.values.sorted { $0.observed == $1.observed ? $0.id < $1.id : $0.observed > $1.observed }
    }
    private func save(_ session: Session) throws {
        guard try JSONEncoder().encode(session).count <= 1_000_000 else { throw Failure("记录过多，保留上次缓存。") }
        try ProtectedStorage().write(session, name: filename); present(session)
    }
    func reload() {
        do { present(try read()) } catch { present(nil); notice = "本机授权读取失败，请重试。" }
    }
    func logout() throws { try ProtectedStorage().remove(filename); present(nil) }
    func mark(_ id: String) throws {
        guard var session = try read(), records.contains(where: { $0.id == id }) else { throw Failure("包裹或账号已变更。") }
        if session.taken.contains(id) { session.taken.remove(id) } else { session.taken.insert(id) }
        try save(session)
    }
    private static func field(_ o: [String: Any], _ keys: String...) -> String? {
        for k in keys {
            if let s = o[k] as? String, !s.isEmpty, s.count <= 280, s.rangeOfCharacter(from: .controlCharacters) == nil { return s }
        }
        return nil
    }
    private static func valid(_ text: String, _ pattern: String) -> Bool {
        !text.isEmpty && text.range(of: pattern, options: [.regularExpression, .anchored]) == text.startIndex..<text.endIndex
    }
    private static func reject(_ obj: [String: Any]) -> Bool {
        let code = obj["code"].map { String(describing: $0) }
        let status = obj["status"].map { String(describing: $0) }
        return (code.map { !["0","200","0000","S0000","SUCCESS"].contains($0) } ?? false) ||
            (status.map { !["0","200"].contains($0) } ?? false) || obj["success"] as? Bool == false
    }
    private func request(_ endpoint: String, parameters: [URLQueryItem] = [], token: String? = nil, body: String? = nil) async throws -> [String: Any] {
        guard var parts = URLComponents(string: endpoint) else { throw Failure("服务地址无效。") }
        if !parameters.isEmpty { parts.queryItems = parameters }
        guard let url = parts.url else { throw Failure("服务地址无效。") }
        var req = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData)
        req.setValue("no-store", forHTTPHeaderField: "Cache-Control")
        req.setValue("application/json", forHTTPHeaderField: "Accept")
        if let token { req.setValue(token, forHTTPHeaderField: "jwt-token") }
        if let body {
            req.httpMethod = "POST"
            req.setValue(body.isEmpty ? "application/x-www-form-urlencoded" : "application/json", forHTTPHeaderField: "Content-Type")
            req.httpBody = Data(body.utf8)
        }
        let reply: ParcelHTTP.Reply
        do { reply = try await ParcelHTTP.execute(req) }
        catch let error as URLError where token != nil && [.timedOut, .networkConnectionLost].contains(error.code) {
            try Task.checkCancellation()
            reply = try await ParcelHTTP.execute(req)
        }
        if reply.status == 401, token != nil { throw Expired() }
        guard (200...299).contains(reply.status) else { throw Failure("服务返回 HTTP \(reply.status)。") }
        guard let obj = try JSONSerialization.jsonObject(with: reply.data) as? [String: Any] else { throw Failure("服务响应格式异常。") }
        let message = (obj["message"] as? String ?? "") + (obj["msg"] as? String ?? "")
        if token != nil && ["登入已失效","登录已失效","未登录"].contains(where: message.contains) { throw Expired() }
        return obj
    }
    private func image(_ value: Any?) throws -> UIImage {
        guard let string = value as? String, string.utf8.count <= 700000,
              let bytes = Data(base64Encoded: String(string.split(separator: ",").last ?? "")),
              let source = CGImageSourceCreateWithData(bytes as CFData, nil),
              let props = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
              let w = props[kCGImagePropertyPixelWidth] as? Int, let h = props[kCGImagePropertyPixelHeight] as? Int,
              (1...4096).contains(w), (1...2048).contains(h), let bitmap = UIImage(data: bytes)
        else { throw Failure("图片读取失败。") }
        return bitmap
    }
    func challenge() async throws -> (String, UIImage) {
        let obj = try await request(member + "/api/user/vcode")
        let data = obj["data"] as? [String: Any] ?? obj
        guard let ticket = data["randValue"] as? String, !ticket.isEmpty, ticket.count <= 1024 else { throw Failure("未收到图形验证码标识。") }
        return (ticket, try image(data["base64Img"]))
    }
    func send(phone: String, ticket: String, answer: String) async throws {
        guard Self.valid(phone,"1[3-9][0-9]{9}"), Self.valid(answer,"[a-zA-Z0-9]{1,10}") else { throw Failure("请核对本人手机号和图形验证码。") }
        let obj = try await request(member + "/api/loginsendsms", parameters: [
            .init(name: "randValue", value: ticket), .init(name: "code", value: answer), .init(name: "username", value: phone)], body: "")
        guard !Self.reject(obj), obj["code"] != nil || obj["status"] != nil || obj["success"] as? Bool == true || obj["data"] as? Bool == true
        else { throw Failure("平台未确认短信请求，请核对图形码。") }
    }
    func login(phone: String, sms: String) async throws {
        guard Self.valid(phone,"1[3-9][0-9]{9}"), Self.valid(sms,"[0-9]{4,8}") else { throw Failure("请核对短信验证码。") }
        let data = try await request(member + "/api/user/login", parameters: [.init(name: "username", value: phone),
            .init(name: "flag", value: "2"), .init(name: "smsCode", value: sms)], body: "")
        let nested = data["data"] as? [String: Any]
        guard !Self.reject(data), let token = nested?["token"] as? String ?? data["data"] as? String ?? data["token"] as? String,
              (8...8192).contains(token.utf8.count), token.utf8.allSatisfy({ (33...126).contains($0) })
        else { throw Failure("登录未成功，请核对短信验证码。") }
        try save(.init(token: token, grant: UUID()))
    }
    private func authorized<T>(_ operation: (Session) async throws -> T) async throws -> T {
        guard let session = try read() else { throw Failure("请先登录如意邻里。") }
        do {
            let result = try await operation(session)
            guard try read()?.grant == session.grant else { throw Failure("账号已切换。") }
            return result
        } catch is Expired {
            if try read()?.grant == session.grant { try logout() }
            throw Failure("登录已失效，请重新授权。")
        }
    }
    func identity() async throws -> UIImage {
        try await authorized { session in
            let data = try await request(member + "/api/user/getPinCode", token: session.token)
            guard !Self.reject(data) else { throw Failure("平台拒绝签发身份码。") }
            return try image(data["data"])
        }
    }
    func queryDetail(_ number: String) async throws {
        try await authorized { session in
            func belongs(_ s: Session) -> Bool { s.snapshots.values.contains { rows in rows.contains { $0.number == number } } }
            guard belongs(session) else { throw Failure("请从当前账号的包裹列表选择运单。") }
            let response = try await request(member + "/api/order/orderDetailByWayBillNo", parameters: [.init(name: "wayBillNo", value: number)], token: session.token)
            guard let base = response["baseOrderInfo"] as? [String: Any], (base["mailNo"] as? String)?.uppercased() == number else {
                throw Failure("服务商未确认同一运单详情。")
            }
            let station = (response["recieveOrderDetailResponse"] as? [String: Any])?["value"] as? [String: Any] ?? [:]
            let other = response["ocOrderDetailResponse"] as? [String: Any] ?? [:]
            let code = Self.field(base,"pickCode","pickupCode") ?? Self.field(station,"stationCode") ?? Self.field(other,"stationCode")
            let group = (response["waybillInfoResultResponses"] as? [[String: Any]])?.first?["waybillProcessInfo"]
            let nodes = group as? [[String: Any]] ?? (group as? [String: Any])?["waybillProcessInfo"] as? [[String: Any]] ?? []
            let trace = nodes.prefix(100).compactMap { n -> String? in
                guard let description = Self.field(n,"description","orderInfo","opName") else { return nil }
                return [Self.field(n,"opTime"), description].compactMap { $0 }.joined(separator: "  ")
            }
            let status = Self.field(base,"statusName")
            guard code != nil || status != nil || !trace.isEmpty else { throw Failure("平台本次未返回详情字段。") }
            guard var current = try read(), current.grant == session.grant, belongs(current) else { throw Failure("账号或包裹已变更。") }
            var details = current.details ?? [:]
            details[number] = .init(code: code, status: status, trace: trace, observed: Date())
            current.details = details
            try save(current)
        }
    }
    func refresh() async throws -> String {
        try await authorized { session in
            var errors: [String] = []
            for channel in ["station","cabinet"] {
                let isStation = channel == "station"
                do {
                    let response = try await request(station + (isStation ? "waitAllOrderList" : "queryCabinetByPhone"),
                        token: session.token, body: isStation ? #"{"flag":1}"# : "{}")
                    if response["success"] as? Bool == false || (response["code"] as? String)?.hasPrefix("E") == true { throw Failure("服务拒绝查询") }
                    guard let data = response["data"] as? [String: Any] else { throw Failure("响应缺少包裹列表") }
                    let rows = try Self.normalize(data, cabinet: !isStation, now: Date())
                    guard var current = try read(), current.grant == session.grant else { throw Failure("账号已切换") }
                    current.snapshots[channel] = rows
                    try save(current)
                } catch is Expired { throw Expired() }
                catch { errors.append((isStation ? "驿站" : "柜机") + "：" + ((error as? Failure)?.text ?? "网络或数据异常")) }
            }
            return errors.isEmpty ? "如意邻里列表已刷新。" : errors.joined(separator: "；")
        }
    }
    private static func arrival(_ row: [String: Any]) -> String? {
        for key in ["inTime", "inputTime"] {
            guard let value = row[key] else { continue }
            let text = String(describing: value)
            if let epoch = Int64(text) {
                let seconds: Int64
                if (946684800...4102444800).contains(epoch) { seconds = epoch }
                else if (946684800000...4102444800000).contains(epoch) { seconds = epoch / 1000 }
                else { continue }
                return Date(timeIntervalSince1970: Double(seconds)).formatted()
            }
            if let date = field(row,key) { return date }
        }
        return nil
    }
    static func normalize(_ data: [String: Any], cabinet: Bool, now: Date) throws -> [RuyiParcel] {
        let keys = cabinet ? ["waitTakeOrderResponseList","takeOrderResponseList"] : ["waitTakeOrderResponseList"]
        guard keys.contains(where: { data[$0] is [Any] }) else { throw Failure("未识别包裹列表") }
        var records: [RuyiParcel] = []
        for key in keys {
            guard let sections = data[key] else { continue }
            guard let groups = sections as? [[String: Any]] else { throw Failure("列表格式变更") }
            for group in groups {
                let rows = group["orderList"] as? [[String: Any]] ?? [group]
                for row in rows {
                    guard let num = field(row,"waybillNo","mailNo","wayBillCode","expressNo")?.uppercased(),
                          valid(num,"[A-Z0-9-]{4,40}"), records.count < 1200 else { throw Failure("包裹数量或单号格式异常") }
                    records.append(.init(number: num, pending: key.hasPrefix("wait"), code: field(row,"pickupCode","takeCode","pickCode"),
                        carrier: field(row,"expressCompanyName","companyName"), station: field(row,"stationName","stationTitle") ?? field(group,"stationName","stationTitle"),
                        address: field(row,"stationAddress","address") ?? field(group,"stationAddress","address"), arrival: arrival(row), observed: now))
                }
            }
        }
        return records
    }
}
