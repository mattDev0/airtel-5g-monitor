import Foundation

/// Asks a router which model it is without logging in. ZLT firmware answers `cmd 80` (`INIT_PAGE`) and
/// `cmd 113` before login with `real_device` / `board_type`, which tells apart two routers that share a
/// gateway IP (the MTN X20 and X17U both use `192.168.0.1`). Read-only; never sends credentials.
public final class RouterIdentityProbe: Sendable {
    private let transport: RouterTransport

    public init(transport: RouterTransport) {
        self.transport = transport
    }

    public func identify(host: String) async -> RouterModel {
        let clean = RouterProfileResolver.cleanHost(host)
        guard !clean.isEmpty, let url = URL(string: "http://\(clean)/cgi-bin/http.cgi") else {
            return .unknown
        }
        for cmd in [80, 113] {
            if let reply = try? await transport.post(
                url: url,
                jsonBody: ["cmd": cmd, "method": "GET", "sessionId": ""],
                timeoutSeconds: 3.0
            ),
               (200...299).contains(reply.statusCode),
               let data = reply.rawBody.data(using: .utf8),
               let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any] {
                let model = Self.modelFrom(json)
                if model != .unknown {
                    return model
                }
            }
        }
        return .unknown
    }

    public static func modelFrom(_ reply: [String: Any]) -> RouterModel {
        if RouterSession.str(reply, "message") == "NO_AUTH" {
            return .unknown
        }
        let keys = ["real_device", "REAL_DEVICE_5G", "board_type", "idu_dev_type"]
        for key in keys {
            let val = RouterSession.str(reply, key).trimmingCharacters(in: .whitespacesAndNewlines)
            if !val.isEmpty {
                let model = RouterModel.fromDeviceName(val)
                if model != .unknown { return model }
            }
        }
        return .unknown
    }
}
