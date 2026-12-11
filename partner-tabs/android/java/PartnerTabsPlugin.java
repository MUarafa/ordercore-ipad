package com.rfy.ordercore.partnertabs;

import android.annotation.SuppressLint;
import android.graphics.Color;
import android.net.Uri;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.JsResult;
import android.webkit.PermissionRequest;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.webkit.ScriptHandler;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

// Partner portals (Talabat, Rabbit, Breadfast...) opened as tabs inside the Cashier app.
// Each tab is its own web view that stays alive and signed in; a small script inside the page
// reports new orders back to the app. A tab that is not on screen is parked off-screen, not
// hidden, so the portal keeps running.
@CapacitorPlugin(name = "PartnerTabs")
public class PartnerTabsPlugin extends Plugin {

    private static final String SHIM =
        "(function(){if(window.__ocShim)return;window.__ocShim=1;window.webkit=window.webkit||{};" +
        "window.webkit.messageHandlers=window.webkit.messageHandlers||{};" +
        "window.webkit.messageHandlers.oc={postMessage:function(s){try{__ocNative.post(String(s))}catch(e){}}};})();\n";

    private final Map<String, WebView> tabs = new HashMap<>();
    private final Map<String, String> homes = new HashMap<>();
    private final Map<String, String> scripts = new HashMap<>();
    private final Map<String, ScriptHandler> handlers = new HashMap<>();
    private int lastW = 1000;
    private int lastH = 700;

    private class Channel {
        private final String id;

        Channel(String id) {
            this.id = id;
        }

        @JavascriptInterface
        public void post(String body) {
            if (body == null || body.length() > 600000) return;
            deliver(id, body);
        }
    }

    private void deliver(String id, String body) {
        final JSObject o = new JSObject();
        o.put("id", id);
        o.put("body", body);
        final WebView main = getBridge().getWebView();
        main.post(() -> main.evaluateJavascript("window.__ocPartner && window.__ocPartner(" + o.toString() + ")", null));
    }

    private void park(WebView wv) {
        View main = getBridge().getWebView();
        wv.setX(main.getWidth() + 400f);
        wv.setY(0f);
    }

    private void setScript(String id, WebView wv, String script) {
        scripts.put(id, SHIM + (script == null ? "" : script));
        ScriptHandler old = handlers.remove(id);
        if (old != null) {
            try { old.remove(); } catch (Exception ignored) { }
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            try {
                handlers.put(id, WebViewCompat.addDocumentStartJavaScript(wv, scripts.get(id), Collections.singleton("*")));
            } catch (Exception ignored) { }
        }
    }

    @SuppressLint({ "SetJavaScriptEnabled", "JavascriptInterface" })
    private WebView create(final String id, String url, String script) {
        final WebView wv = new WebView(getActivity());
        WebSettings s = wv.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setSupportMultipleWindows(false);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        // portals expect a normal browser
        String ua = s.getUserAgentString();
        if (ua != null) s.setUserAgentString(ua.replace("; wv", "").replace("Version/4.0 ", ""));
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true);
        wv.setBackgroundColor(Color.WHITE);
        wv.addJavascriptInterface(new Channel(id), "__ocNative");
        wv.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri u = request.getUrl();
                String scheme = u == null ? "" : String.valueOf(u.getScheme());
                return !("https".equals(scheme) || "http".equals(scheme));
            }

            @Override
            public void onPageStarted(WebView view, String u, android.graphics.Bitmap favicon) {
                // older system web views have no start-of-page scripts: run it here instead
                if (!handlers.containsKey(id)) {
                    String sc = scripts.get(id);
                    if (sc != null) view.evaluateJavascript(sc, null);
                }
            }

            @Override
            public void onPageFinished(WebView view, String u) {
                CookieManager.getInstance().flush();
                if (!handlers.containsKey(id)) {
                    String sc = scripts.get(id);
                    if (sc != null) view.evaluateJavascript(sc, null);
                }
            }

            @Override
            public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                // the page's process died: build the tab again where it was
                final String home = homes.get(id);
                final String sc = scripts.get(id);
                final float x = view.getX();
                final float y = view.getY();
                final ViewGroup.LayoutParams lp = view.getLayoutParams();
                ViewGroup parent = (ViewGroup) view.getParent();
                if (parent != null) parent.removeView(view);
                handlers.remove(id);
                tabs.remove(id);
                view.destroy();
                if (home != null) {
                    WebView again = create(id, home, sc == null ? "" : sc.substring(Math.min(sc.length(), SHIM.length())));
                    if (lp != null) again.setLayoutParams(lp);
                    again.setX(x);
                    again.setY(y);
                }
                return true;
            }
        });
        wv.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onJsAlert(WebView view, String u, String message, JsResult result) {
                result.confirm();
                return true;
            }

            @Override
            public boolean onJsConfirm(WebView view, String u, String message, JsResult result) {
                result.confirm();
                return true;
            }

            @Override
            public void onPermissionRequest(PermissionRequest request) {
                request.deny();
            }
        });
        ViewGroup parent = (ViewGroup) getBridge().getWebView().getParent();
        parent.addView(wv, new ViewGroup.LayoutParams(Math.max(lastW, 600), Math.max(lastH, 400)));
        park(wv);
        tabs.put(id, wv);
        homes.put(id, url);
        setScript(id, wv, script);
        wv.loadUrl(url);
        return wv;
    }

    @PluginMethod
    public void open(final PluginCall call) {
        final String id = call.getString("id", "");
        final String url = call.getString("url", "");
        final String script = call.getString("script", "");
        if (id == null || id.isEmpty() || url == null || !url.startsWith("https://")) {
            call.reject("A partner tab needs an id and an https address.");
            return;
        }
        getActivity().runOnUiThread(() -> {
            try {
                WebView old = tabs.get(id);
                JSObject r = new JSObject();
                if (old != null) {
                    setScript(id, old, script);
                    if (!url.equals(homes.get(id))) {
                        homes.put(id, url);
                        old.loadUrl(url);
                    }
                    r.put("created", false);
                } else {
                    create(id, url, script);
                    r.put("created", true);
                }
                call.resolve(r);
            } catch (Exception e) {
                call.reject(String.valueOf(e.getMessage()));
            }
        });
    }

    @PluginMethod
    public void show(final PluginCall call) {
        final String id = call.getString("id", "");
        final double left = call.getDouble("left", 0.0);
        final double top = call.getDouble("top", 0.0);
        final double width = call.getDouble("width", 0.0);
        final double height = call.getDouble("height", 0.0);
        getActivity().runOnUiThread(() -> {
            WebView wv = tabs.get(id);
            if (wv == null || width < 50 || height < 50) {
                call.reject("That tab is not open.");
                return;
            }
            View main = getBridge().getWebView();
            float d = getContext().getResources().getDisplayMetrics().density;
            int w = Math.round((float) width * d);
            int h = Math.round((float) height * d);
            lastW = w;
            lastH = h;
            for (Map.Entry<String, WebView> e : tabs.entrySet()) {
                if (!e.getKey().equals(id)) park(e.getValue());
            }
            ViewGroup.LayoutParams lp = wv.getLayoutParams();
            lp.width = w;
            lp.height = h;
            wv.setLayoutParams(lp);
            wv.setX(main.getX() + (float) left * d);
            wv.setY(main.getY() + (float) top * d);
            wv.bringToFront();
            call.resolve(info(id, wv));
        });
    }

    @PluginMethod
    public void hide(final PluginCall call) {
        getActivity().runOnUiThread(() -> {
            for (WebView wv : tabs.values()) park(wv);
            call.resolve();
        });
    }

    @PluginMethod
    public void reload(final PluginCall call) {
        final String id = call.getString("id", "");
        final boolean home = Boolean.TRUE.equals(call.getBoolean("home", false));
        getActivity().runOnUiThread(() -> {
            WebView wv = tabs.get(id);
            if (wv == null) {
                call.reject("That tab is not open.");
                return;
            }
            String u = homes.get(id);
            if ((home || wv.getUrl() == null) && u != null) wv.loadUrl(u); else wv.reload();
            call.resolve();
        });
    }

    @PluginMethod
    public void close(final PluginCall call) {
        final String id = call.getString("id", "");
        getActivity().runOnUiThread(() -> {
            WebView wv = tabs.remove(id);
            homes.remove(id);
            scripts.remove(id);
            handlers.remove(id);
            if (wv != null) {
                ViewGroup parent = (ViewGroup) wv.getParent();
                if (parent != null) parent.removeView(wv);
                wv.destroy();
            }
            call.resolve();
        });
    }

    @PluginMethod
    public void run(final PluginCall call) {
        final String id = call.getString("id", "");
        final String js = call.getString("js", "");
        getActivity().runOnUiThread(() -> {
            WebView wv = tabs.get(id);
            if (wv == null) {
                call.reject("That tab is not open.");
                return;
            }
            wv.evaluateJavascript(js, value -> {
                JSObject r = new JSObject();
                r.put("value", String.valueOf(value));
                call.resolve(r);
            });
        });
    }

    @PluginMethod
    public void state(final PluginCall call) {
        getActivity().runOnUiThread(() -> {
            JSArray list = new JSArray();
            for (Map.Entry<String, WebView> e : tabs.entrySet()) list.put(info(e.getKey(), e.getValue()));
            JSObject r = new JSObject();
            r.put("tabs", list);
            call.resolve(r);
        });
    }

    @PluginMethod
    public void keepAwake(final PluginCall call) {
        final boolean on = !Boolean.FALSE.equals(call.getBoolean("on", true));
        getActivity().runOnUiThread(() -> {
            if (on) getActivity().getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            else getActivity().getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            call.resolve();
        });
    }

    private JSObject info(String id, WebView wv) {
        JSObject o = new JSObject();
        o.put("id", id);
        o.put("url", wv.getUrl() == null ? "" : wv.getUrl());
        o.put("title", wv.getTitle() == null ? "" : wv.getTitle());
        return o;
    }

    @Override
    protected void handleOnPause() {
        CookieManager.getInstance().flush();
    }
}
