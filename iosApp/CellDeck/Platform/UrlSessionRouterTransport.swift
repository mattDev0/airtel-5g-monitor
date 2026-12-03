import Foundation
import CellDeckShared

final class UrlSessionRouterTransport: RouterHttpTransport {
    private let session: URLSession

    init() {
        let config = URLSessionConfiguration.ephemeral
        config.waitsForConnectivity = false
        config.requestCachePolicy = .reloadIgnoringLocalCacheData
        self.session = URLSession(configuration: config)
    }

    func post(url: String, body: String, timeoutMs: Int64) async throws -> HttpResponse {
        guard let targetUrl = URL(string: url) else {
            throw NSError(
                domain: "dev.mattdev0.celldeck",
                code: -1,
                userInfo: [NSLocalizedDescriptionKey: "Invalid router URL: \(url)"],
            )
        }
        var request = URLRequest(url: targetUrl)
        request.httpMethod = "POST"
        request.timeoutInterval = max(2.0, Double(timeoutMs) / 1000.0)
        request.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        request.httpBody = body.data(using: .utf8)

        let (data, response) = try await session.data(for: request)
        let statusCode = Int32((response as? HTTPURLResponse)?.statusCode ?? 0)
        // ZLT firmware (e.g. cmd 402 dhcp_list_info) can emit invalid UTF-8 bytes inside JSON keys;
        // String(decoding:as:) replaces malformed sequences with U+FFFD instead of dropping the body.
        let responseBody = String(decoding: data, as: UTF8.self)
        return HttpResponse(statusCode: statusCode, body: responseBody)
    }
}
