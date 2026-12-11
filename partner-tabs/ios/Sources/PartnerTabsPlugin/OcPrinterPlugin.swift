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
        CAPPluginMethod(name: "send", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "scan", returnType: CAPPluginReturnPromise)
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

    // this device's own addresses on the shop network
    func localIPv4() -> [String] {
        var out: [String] = []
        var ifaddr: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&ifaddr) == 0 else { return out }
        defer { freeifaddrs(ifaddr) }
        var p = ifaddr
        while let cur = p {
            let i = cur.pointee
            if let sa = i.ifa_addr, sa.pointee.sa_family == UInt8(AF_INET) {
                let name = String(cString: i.ifa_name)
                if name.hasPrefix("en") {
                    var host = [CChar](repeating: 0, count: Int(NI_MAXHOST))
                    if getnameinfo(sa, socklen_t(sa.pointee.sa_len), &host, socklen_t(host.count), nil, 0, NI_NUMERICHOST) == 0 {
                        let ip = String(cString: host)
                        if isPrivate(ip) { out.append(ip) }
                    }
                }
            }
            p = i.ifa_next
        }
        return out
    }

    // Looks on the shop network (the same network the tablet is on) for machines that answer on the printer port.
    @objc func scan(_ call: CAPPluginCall) {
        let port = call.getInt("port") ?? 9100
        let timeout = Double(max(200, min(2000, call.getInt("timeout") ?? 700))) / 1000.0
        guard port >= 1, port <= 65535, let nwPort = NWEndpoint.Port(rawValue: UInt16(port)) else {
            call.reject("bad_printer")
            return
        }
        queue.async {
            let mine = self.localIPv4()
            var bases: [String] = []
            for ip in mine {
                let parts = ip.split(separator: ".")
                let base = parts[0] + "." + parts[1] + "." + parts[2] + "."
                if !bases.contains(String(base)) { bases.append(String(base)) }
            }
            var found: [String] = []
            var conns: [NWConnection] = []
            for base in bases {
                for n in 1...254 {
                    let host = base + String(n)
                    if mine.contains(host) { continue }
                    let conn = NWConnection(host: NWEndpoint.Host(host), port: nwPort, using: .tcp)
                    conn.stateUpdateHandler = { state in
                        if case .ready = state {
                            if !found.contains(host) { found.append(host) }
                            conn.cancel()
                        }
                    }
                    conns.append(conn)
                    conn.start(queue: self.queue)
                }
            }
            self.queue.asyncAfter(deadline: .now() + timeout + 0.4) {
                for c in conns { c.cancel() }
                call.resolve(["hosts": found.sorted(), "self": mine.first ?? ""])
            }
        }
    }
}
