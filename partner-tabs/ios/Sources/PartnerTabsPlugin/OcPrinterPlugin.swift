import Foundation
import Capacitor
import Network

// Sends a ready page to a receipt printer on the shop's own network (Wi-Fi or cable).
// Only private network addresses are accepted: the app can never be told to connect anywhere else.
@objc(OcPrinterPlugin)
public class OcPrinterPlugin: CAPPlugin, CAPBridgedPlugin {
    public let identifier = "OcPrinterPlugin"
    public let jsName = "OcPrinter"
    public let pluginMethods: [CAPPluginMethod] = [
        CAPPluginMethod(name: "send", returnType: CAPPluginReturnPromise)
    ]

    let queue = DispatchQueue(label: "oc.printer")

    func isPrivate(_ host: String) -> Bool {
        let parts = host.split(separator: ".").compactMap { Int($0) }
        if parts.count != 4 || host.split(separator: ".").count != 4 { return false }
        for p in parts where p < 0 || p > 255 { return false }
        if parts[0] == 10 { return true }
        if parts[0] == 192 && parts[1] == 168 { return true }
        if parts[0] == 172 && parts[1] >= 16 && parts[1] <= 31 { return true }
        if parts[0] == 169 && parts[1] == 254 { return true }
        return false
    }

    @objc func send(_ call: CAPPluginCall) {
        let host = call.getString("host") ?? ""
        let port = call.getInt("port") ?? 9100
        guard isPrivate(host), port >= 1, port <= 65535,
              let text = call.getString("data"), let bytes = Data(base64Encoded: text), !bytes.isEmpty,
              let nwPort = NWEndpoint.Port(rawValue: UInt16(port)) else {
            call.reject("bad_printer")
            return
        }
        let conn = NWConnection(host: NWEndpoint.Host(host), port: nwPort, using: .tcp)
        var finished = false
        let finish: (Bool) -> Void = { ok in
            if finished { return }
            finished = true
            conn.cancel()
            if ok { call.resolve() } else { call.reject("unreachable") }
        }
        conn.stateUpdateHandler = { state in
            switch state {
            case .ready:
                conn.send(content: bytes, completion: .contentProcessed { error in
                    self.queue.asyncAfter(deadline: .now() + 0.3) { finish(error == nil) }
                })
            case .failed, .cancelled:
                finish(false)
            case .waiting:
                finish(false)
            default:
                break
            }
        }
        conn.start(queue: queue)
        queue.asyncAfter(deadline: .now() + 8) { finish(false) }
    }
}
