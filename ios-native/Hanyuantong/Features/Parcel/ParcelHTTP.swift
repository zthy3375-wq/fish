import Foundation

final class ParcelHTTP: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    struct Reply {
        let status: Int
        let data: Data
        let retryAfter: TimeInterval
    }

    private static let delegate = ParcelHTTP()
    private static let session: URLSession = {
        let config = URLSessionConfiguration.ephemeral
        config.httpShouldSetCookies = false
        config.urlCache = nil
        config.timeoutIntervalForRequest = 7
        config.timeoutIntervalForResource = 12
        return URLSession(configuration: config, delegate: delegate, delegateQueue: nil)
    }()

    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }

    static func formValue(_ value: String) -> String? {
        let allowed = CharacterSet(charactersIn: "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~")
        return value.addingPercentEncoding(withAllowedCharacters: allowed)
    }

    static func send(_ url: URL, _ form: [String: String]?, _ token: String?) async throws -> Reply {
        var request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData)
        request.setValue("no-store", forHTTPHeaderField: "Cache-Control")
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        if let token { request.setValue("Bearer " + token, forHTTPHeaderField: "Authorization") }
        if let form {
            let body = try form.map { key, value in
                guard let encoded = formValue(value) else { throw URLError(.badServerResponse) }
                return key + "=" + encoded
            }.joined(separator: "&")
            request.httpMethod = "POST"
            request.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
            request.httpBody = Data(body.utf8)
        }
        return try await execute(request)
    }

    static func execute(_ request: URLRequest) async throws -> Reply {
        let (bytes, response) = try await session.bytes(for: request)
        guard let http = response as? HTTPURLResponse else { throw URLError(.badServerResponse) }
        let maximum = 1_048_576
        guard response.expectedContentLength <= Int64(maximum) else { throw URLError(.dataLengthExceedsMaximum) }
        var data = Data()
        for try await byte in bytes {
            guard data.count < maximum else { throw URLError(.dataLengthExceedsMaximum) }
            data.append(byte)
        }
        return .init(status: http.statusCode, data: data, retryAfter: Double(http.value(forHTTPHeaderField: "Retry-After") ?? "") ?? 0)
    }
}
