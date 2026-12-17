import Foundation
import Capacitor
import WebKit
import UIKit

// Partner portals (Talabat, Rabbit, Breadfast...) opened as tabs inside the Cashier app.
// Each tab is its own web view that stays alive and signed in; a small script inside the page
// reports new orders back to the app. A tab that is not on screen is parked off-screen, not
// hidden, so the portal keeps running.
@objc(PartnerTabsPlugin)
public class PartnerTabsPlugin: CAPPlugin, CAPBridgedPlugin {
    public let identifier = "PartnerTabsPlugin"
    public let jsName = "PartnerTabs"
    public let pluginMethods: [CAPPluginMethod] = [
        CAPPluginMethod(name: "open", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "show", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "hide", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "reload", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "close", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "run", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "state", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "keepAwake", returnType: CAPPluginReturnPromise)
    ]

    var tabs: [String: WKWebView] = [:]
    var homes: [String: URL] = [:]
    var proxies: [String: PartnerMessageProxy] = [:]
    var lastFrame: CGRect = CGRect(x: 0, y: 0, width: 1024, height: 700)

    func idOf(_ webView: WKWebView) -> String? {
        for (k, v) in tabs where v === webView { return k }
        return nil
    }

    func parked(_ size: CGSize) -> CGRect {
        let w = self.bridge?.viewController?.view.bounds.width ?? 2000
        return CGRect(x: w + 200, y: 0, width: max(size.width, 600), height: max(size.height, 400))
    }

    func info(_ id: String, _ wv: WKWebView) -> [String: Any] {
        return ["id": id, "url": wv.url?.absoluteString ?? "", "title": wv.title ?? "", "loading": wv.isLoading]
    }

    @objc func open(_ call: CAPPluginCall) {
        guard let id = call.getString("id"), !id.isEmpty,
              let urlText = call.getString("url"), let url = URL(string: urlText), url.scheme == "https" else {
            call.reject("A partner tab needs an id and an https address.")
            return
        }
        let script = call.getString("script") ?? ""
        DispatchQueue.main.async {
            if let old = self.tabs[id] {
                let c = old.configuration.userContentController
                c.removeAllUserScripts()
                if !script.isEmpty {
                    c.addUserScript(WKUserScript(source: script, injectionTime: .atDocumentStart, forMainFrameOnly: true))
                }
                if self.homes[id] != url { self.homes[id] = url; old.load(URLRequest(url: url)) }
                call.resolve(["created": false])
                return
            }
            guard let host = self.bridge?.viewController?.view else { call.reject("No screen."); return }
            let cfg = WKWebViewConfiguration()
            cfg.websiteDataStore = WKWebsiteDataStore.default()
            cfg.allowsInlineMediaPlayback = true
            // the portal's own new-order sound must ring without anyone touching the screen
            cfg.mediaTypesRequiringUserActionForPlayback = []
            // portals expect a normal browser
            cfg.applicationNameForUserAgent = "Version/18.5 Safari/605.1.15"
            cfg.defaultWebpagePreferences.preferredContentMode = .desktop
            let proxy = PartnerMessageProxy(plugin: self, id: id)
            let ucc = WKUserContentController()
            ucc.add(proxy, name: "oc")
            if !script.isEmpty {
                ucc.addUserScript(WKUserScript(source: script, injectionTime: .atDocumentStart, forMainFrameOnly: true))
            }
            cfg.userContentController = ucc
            let wv = WKWebView(frame: self.parked(self.lastFrame.size), configuration: cfg)
            wv.navigationDelegate = self
            wv.uiDelegate = self
            wv.allowsBackForwardNavigationGestures = true
            wv.backgroundColor = UIColor.white
            host.addSubview(wv)
            self.tabs[id] = wv
            self.homes[id] = url
            self.proxies[id] = proxy
            wv.load(URLRequest(url: url))
            call.resolve(["created": true])
        }
    }

    @objc func show(_ call: CAPPluginCall) {
        guard let id = call.getString("id") else { call.reject("No id."); return }
        let left = CGFloat(call.getDouble("left") ?? 0)
        let top = CGFloat(call.getDouble("top") ?? 0)
        let width = CGFloat(call.getDouble("width") ?? 0)
        let height = CGFloat(call.getDouble("height") ?? 0)
        DispatchQueue.main.async {
            guard let wv = self.tabs[id], let host = self.bridge?.viewController?.view, width > 50, height > 50 else {
                call.reject("That tab is not open.")
                return
            }
            var inset = UIEdgeInsets.zero
            if let main = self.bridge?.webView { inset = main.scrollView.adjustedContentInset }
            let frame = CGRect(x: inset.left + left, y: inset.top + top, width: width, height: height)
            self.lastFrame = frame
            for (k, v) in self.tabs where k != id { v.frame = self.parked(frame.size) }
            wv.frame = frame
            host.bringSubviewToFront(wv)
            call.resolve(self.info(id, wv))
        }
    }

    @objc func hide(_ call: CAPPluginCall) {
        DispatchQueue.main.async {
            for (_, v) in self.tabs { v.frame = self.parked(self.lastFrame.size) }
            call.resolve()
        }
    }

    @objc func reload(_ call: CAPPluginCall) {
        guard let id = call.getString("id") else { call.reject("No id."); return }
        let home = call.getBool("home") ?? false
        DispatchQueue.main.async {
            guard let wv = self.tabs[id] else { call.reject("That tab is not open."); return }
            if home || wv.url == nil, let u = self.homes[id] { wv.load(URLRequest(url: u)) } else { wv.reload() }
            call.resolve()
        }
    }

    @objc func close(_ call: CAPPluginCall) {
        guard let id = call.getString("id") else { call.reject("No id."); return }
        DispatchQueue.main.async {
            if let wv = self.tabs[id] {
                wv.configuration.userContentController.removeScriptMessageHandler(forName: "oc")
                wv.removeFromSuperview()
            }
            self.tabs[id] = nil
            self.homes[id] = nil
            self.proxies[id] = nil
            call.resolve()
        }
    }

    @objc func run(_ call: CAPPluginCall) {
        guard let id = call.getString("id"), let js = call.getString("js") else { call.reject("No id or script."); return }
        DispatchQueue.main.async {
            guard let wv = self.tabs[id] else { call.reject("That tab is not open."); return }
            wv.evaluateJavaScript(js) { value, error in
                if let error = error { call.reject(error.localizedDescription); return }
                call.resolve(["value": String(describing: value ?? "")])
            }
        }
    }

    @objc func state(_ call: CAPPluginCall) {
        DispatchQueue.main.async {
            var list: [[String: Any]] = []
            for (k, v) in self.tabs { list.append(self.info(k, v)) }
            call.resolve(["tabs": list])
        }
    }

    @objc func keepAwake(_ call: CAPPluginCall) {
        let on = call.getBool("on") ?? true
        DispatchQueue.main.async {
            UIApplication.shared.isIdleTimerDisabled = on
            call.resolve()
        }
    }

    // hand a message from a portal page to the Cashier screen
    func deliver(_ data: [String: Any]) {
        guard let json = try? JSONSerialization.data(withJSONObject: data, options: []),
              let text = String(data: json, encoding: .utf8) else { return }
        DispatchQueue.main.async {
            self.bridge?.webView?.evaluateJavaScript("window.__ocPartner && window.__ocPartner(" + text + ")", completionHandler: nil)
        }
    }

    func received(id: String, body: String) {
        deliver(["id": id, "body": body])
    }

    // the partner's own site: its address without the sub-domain
    static func site(_ host: String) -> String {
        let p = host.lowercased().split(separator: ".").map { String($0) }
        if p.count <= 2 { return host.lowercased() }
        let keep = (p[p.count - 1].count == 2 && p[p.count - 2].count <= 3) ? 3 : 2
        return p.suffix(keep).joined(separator: ".")
    }

    // a message counts only when it comes from a secure page of the partner's own site
    func allowed(id: String, from url: URL?) -> Bool {
        guard let home = homes[id], let homeHost = home.host, let u = url, u.scheme == "https", let h = u.host?.lowercased() else { return false }
        let s = PartnerTabsPlugin.site(homeHost)
        return h == s || h.hasSuffix("." + s)
    }
}

class PartnerMessageProxy: NSObject, WKScriptMessageHandler {
    weak var plugin: PartnerTabsPlugin?
    let id: String

    init(plugin: PartnerTabsPlugin, id: String) {
        self.plugin = plugin
        self.id = id
    }

    func userContentController(_ userContentController: WKUserContentController, didReceive message: WKScriptMessage) {
        guard let text = message.body as? String, text.count < 600000 else { return }
        // never an advert frame, never another site opened inside the tab
        guard message.frameInfo.isMainFrame, plugin?.allowed(id: id, from: message.frameInfo.request.url) == true else { return }
        plugin?.received(id: id, body: text)
    }
}

extension PartnerTabsPlugin: WKNavigationDelegate, WKUIDelegate {
    public func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        if let id = idOf(webView) { self.notifyListeners("state", data: info(id, webView)) }
    }

    public func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) {
        if let id = idOf(webView) {
            var d = info(id, webView)
            d["error"] = error.localizedDescription
            self.notifyListeners("state", data: d)
        }
    }

    public func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
        if let id = idOf(webView) {
            var d = info(id, webView)
            d["error"] = error.localizedDescription
            self.notifyListeners("state", data: d)
        }
    }

    public func webViewWebContentProcessDidTerminate(_ webView: WKWebView) {
        webView.reload()
    }

    // links that want a new window open in the same tab: the app has no other windows
    public func webView(_ webView: WKWebView, createWebViewWith configuration: WKWebViewConfiguration, for navigationAction: WKNavigationAction, windowFeatures: WKWindowFeatures) -> WKWebView? {
        if navigationAction.targetFrame == nil, let u = navigationAction.request.url, u.scheme == "https" {
            webView.load(navigationAction.request)
        }
        return nil
    }

    public func webView(_ webView: WKWebView, runJavaScriptAlertPanelWithMessage message: String, initiatedByFrame frame: WKFrameInfo, completionHandler: @escaping () -> Void) {
        completionHandler()
    }

    public func webView(_ webView: WKWebView, runJavaScriptConfirmPanelWithMessage message: String, initiatedByFrame frame: WKFrameInfo, completionHandler: @escaping (Bool) -> Void) {
        completionHandler(true)
    }
}
