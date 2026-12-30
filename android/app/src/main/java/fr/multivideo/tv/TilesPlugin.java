package fr.multivideo.tv;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.http.SslError;
import android.os.Build;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.PermissionRequest;
import android.webkit.SafeBrowsingResponse;
import android.webkit.SslErrorHandler;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebBackForwardList;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebStorage;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.webkit.ProfileStore;
import androidx.annotation.RequiresApi;
import androidx.webkit.WebSettingsCompat;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import org.json.JSONObject;

/**
 * Affiche plusieurs fenêtres vidéo natives (une WebView par vidéo) SOUS l'interface
 * Capacitor, qui est transparente. Position et taille sont des fractions de l'écran (0 à 1).
 */
@CapacitorPlugin(name = "Tiles")
public class TilesPlugin extends Plugin {

    private static final String PRIVATE = "prive-";
    private static final int BAR = 30;
    private static TilesPlugin instance;
    /** Vrai si le moteur web vient de planter : l'interface évite alors de tout rouvrir. */
    private static boolean crashed = false;

    private FrameLayout stage;
    private View cursor;
    private String cursorTile;
    private float cursorX;
    private float cursorY;
    private String detachScript = "";
    private PhoneServer phone;
    private String profileName;
    private volatile boolean blockHttp = true;
    private boolean typing;
    private boolean longPress;
    private boolean touching;
    private final Map<String, Tile> tiles = new HashMap<>();

    static TilesPlugin current() {
        return instance;
    }

    private static class Tile {

        FrameLayout box;
        WebView web;
        LinearLayout bar;
        TextView incrust;
        /** Écran « site bloqué » posé sur la page, et adresse concernée. */
        View blocked;
        String blockedUrl = "";
        /** Dernière page principale demandée (lue aussi par le fil réseau). */
        volatile String target = "";
        String upgraded = "";
        long upgradedAt;
        View fullscreen;
        WebChromeClient.CustomViewCallback fullscreenCallback;
        double x = 0;
        double y = 0;
        double w = 0.5;
        double h = 0.5;
        boolean detached = false;
    }

    // ------------------------------------------------------------------ cycle de vie

    @Override
    public void load() {
        instance = this;
        newPrivateSession();
        detachScript = readAsset("public/detach.js");

        stage = new FrameLayout(getActivity());
        stage.setBackgroundColor(Color.BLACK);
        stage.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        stage.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l != or - ol || b - t != ob - ot) {
                stage.post(this::layoutAll);
            }
        });
        ViewGroup content = getActivity().findViewById(android.R.id.content);
        content.addView(stage, 0, new FrameLayout.LayoutParams(-1, -1));

        cursor = new View(getActivity());
        GradientDrawable dot = new GradientDrawable();
        dot.setShape(GradientDrawable.OVAL);
        dot.setColor(0xCCFFB300);
        dot.setStroke(dp(2), Color.BLACK);
        cursor.setBackground(dot);
        cursor.setVisibility(View.GONE);
        stage.addView(cursor, new FrameLayout.LayoutParams(dp(18), dp(18)));

        getBridge().getWebView().setBackgroundColor(Color.TRANSPARENT);
        phone = new PhoneServer((url) -> {
            JSObject data = new JSObject();
            data.put("url", url);
            notifyListeners("link", data, true);
        });
        phone.start();
    }

    @Override
    protected void handleOnStop() {
        sendAll("suspend");
        super.handleOnStop();
    }

    @Override
    protected void handleOnStart() {
        super.handleOnStart();
        sendAll("resume");
    }

    @Override
    protected void handleOnDestroy() {
        if (phone != null) {
            phone.stop();
        }
        wipeAll();
        if (instance == this) {
            instance = null;
        }
        super.handleOnDestroy();
    }

    /** Toutes les WebView partagent le même moteur : s'il plante, on relance l'écran. */
    void recoverFromCrash() {
        if (!crashed) {
            crashed = true;
            getActivity().recreate();
        }
    }

    // ------------------------------------------------------------------ méthodes appelées en JS

    @PluginMethod
    public void info(PluginCall call) {
        JSObject r = new JSObject();
        r.put("address", phone.address());
        r.put("pin", phone.pin());
        r.put("crashed", crashed);
        crashed = false;
        call.resolve(r);
    }

    /** kind : "video" (fichier ou flux direct) ou "page". */
    @PluginMethod
    public void open(PluginCall call) {
        String id = call.getString("id");
        String url = call.getString("url");
        String kind = call.getString("kind", "page");
        if (id == null || url == null || !(url.startsWith("http://") || url.startsWith("https://"))) {
            call.reject("Lien invalide");
            return;
        }
        ui(() -> {
            Tile t = tiles.get(id);
            if (t == null) {
                t = createTile(id);
            }
            closeFullscreen(t);
            t.x = call.getDouble("x", t.x);
            t.y = call.getDouble("y", t.y);
            t.w = call.getDouble("w", t.w);
            t.h = call.getDouble("h", t.h);
            t.detached = false;
            place(t);
            unblock(t);
            t.upgraded = "";
            String safe = blockHttp && isHttp(url) ? upgrade(t, url) : url;
            t.target = safe;
            if ("video".equals(kind)) {
                t.web.loadDataWithBaseURL(safe, videoHtml(safe), "text/html", "utf-8", null);
            } else {
                t.web.loadUrl(safe);
            }
            call.resolve();
        });
    }

    @PluginMethod
    public void bounds(PluginCall call) {
        ui(() -> {
            Tile t = tiles.get(call.getString("id"));
            if (t != null) {
                t.x = call.getDouble("x", t.x);
                t.y = call.getDouble("y", t.y);
                t.w = call.getDouble("w", t.w);
                t.h = call.getDouble("h", t.h);
                place(t);
            }
            call.resolve();
        });
    }

    /** ids : de l'arrière vers l'avant. */
    @PluginMethod
    public void order(PluginCall call) {
        JSArray ids = call.getArray("ids", new JSArray());
        ui(() -> {
            for (int i = 0; i < ids.length(); i++) {
                Tile t = tiles.get(ids.optString(i));
                if (t != null) {
                    t.box.bringToFront();
                }
            }
            cursor.bringToFront();
            call.resolve();
        });
    }

    @PluginMethod
    public void close(PluginCall call) {
        ui(() -> {
            String id = call.getString("id");
            if (id != null && id.equals(cursorTile)) {
                stopCursor();
            }
            Tile t = tiles.remove(id);
            if (t != null) {
                closeFullscreen(t);
                stage.removeView(t.box);
                t.web.stopLoading();
                t.web.destroy();
            }
            call.resolve();
        });
    }

    /** action : toggle, forward, rewind, detach, attach, reload. */
    @PluginMethod
    public void control(PluginCall call) {
        String action = call.getString("action", "");
        ui(() -> {
            Tile t = tiles.get(call.getString("id"));
            if (t != null) {
                if ("detach".equals(action)) {
                    t.detached = true;
                } else if ("attach".equals(action)) {
                    t.detached = false;
                }
                if ("reload".equals(action)) {
                    t.web.reload();
                } else {
                    send(t, action);
                }
            }
            call.resolve();
        });
    }

    /** La page contient-elle une vidéo, et quelle était la page précédente ? */
    @PluginMethod
    public void probe(PluginCall call) {
        ui(() -> {
            Tile t = tiles.get(call.getString("id"));
            if (t == null) {
                call.reject("Fenêtre introuvable");
                return;
            }
            WebBackForwardList history = t.web.copyBackForwardList();
            int at = history.getCurrentIndex();
            // On saute les entrées identiques : rouvrir la même vidéo la jouerait en double.
            int before = at - 1;
            while (before >= 0 && history.getItemAtIndex(before).getUrl().equals(history.getItemAtIndex(at).getUrl())) {
                before--;
            }
            String previous = before >= 0 ? history.getItemAtIndex(before).getUrl() : "";
            t.web.evaluateJavascript(HAS_VIDEO, (found) -> {
                JSObject r = new JSObject();
                r.put("video", "true".equals(found));
                r.put("previous", previous.startsWith("http") ? previous : "");
                call.resolve(r);
            });
        });
    }

    /** Ferme tout et efface cookies, stockage et cache de la navigation. */
    @PluginMethod
    public void wipe(PluginCall call) {
        ui(() -> {
            wipeAll();
            newPrivateSession();
            call.resolve();
        });
    }

    /** blockHttp : refuse les pages non chiffrées (après avoir essayé leur version https). */
    @PluginMethod
    public void security(PluginCall call) {
        ui(() -> {
            blockHttp = Boolean.TRUE.equals(call.getBoolean("blockHttp", true));
            for (Tile t : tiles.values()) {
                applyMixedContent(t);
            }
            call.resolve();
        });
    }

    /** Un seul son à la fois : id = la fenêtre qui garde le son (absent = tout muet). */
    @PluginMethod
    public void sound(PluginCall call) {
        ui(() -> {
            String id = call.getString("id");
            for (Map.Entry<String, Tile> e : tiles.entrySet()) {
                setMuted(e.getValue(), !e.getKey().equals(id));
            }
            call.resolve();
        });
    }

    /** Active le pointeur et la barre de navigation dans une fenêtre (sans id : les retire). */
    @PluginMethod
    public void pointer(PluginCall call) {
        ui(() -> {
            String id = call.getString("id");
            stopCursor();
            if (id == null) {
                call.resolve();
                return;
            }
            Tile t = tiles.get(id);
            if (t == null) {
                call.reject("Fenêtre introuvable");
                return;
            }
            cursorTile = id;
            typing = false;
            showBar(t, true);
            stage.removeCallbacks(watchVideo);
            stage.post(watchVideo);
            cursorX = t.box.getWidth() / 2f;
            cursorY = t.box.getHeight() / 2f;
            stage.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
            t.web.setFocusable(true);
            t.web.setFocusableInTouchMode(true);
            t.web.requestFocus();
            cursor.setVisibility(View.VISIBLE);
            cursor.bringToFront();
            drawCursor(t);
            call.resolve();
        });
    }

    /** Ouvre le clavier de la télé sur le champ actif de l'interface. */
    @PluginMethod
    public void keyboard(PluginCall call) {
        ui(() -> {
            WebView web = getBridge().getWebView();
            web.requestFocus();
            InputMethodManager imm = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
            imm.showSoftInput(web, 0);
            call.resolve();
        });
    }

    @PluginMethod
    public void exit(PluginCall call) {
        call.resolve();
        ui(() -> getActivity().finish());
    }

    // ------------------------------------------------------------------ fenêtres

    @SuppressLint("SetJavaScriptEnabled")
    private Tile createTile(String id) {
        Tile t = new Tile();
        t.box = new FrameLayout(getActivity());
        t.box.setBackgroundColor(Color.BLACK);
        t.web = new WebView(getActivity());
        // À faire avant tout autre réglage : la page vit dans le profil privé.
        if (multiProfile()) {
            WebViewCompat.setProfile(t.web, profileName);
        }
        t.web.setBackgroundColor(Color.BLACK);
        t.web.setFocusable(false);
        t.web.setFocusableInTouchMode(false);

        WebSettings s = t.web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        applyMixedContent(t);
        if (WebViewFeature.isFeatureSupported(WebViewFeature.SAFE_BROWSING_ENABLE)) {
            WebSettingsCompat.setSafeBrowsingEnabled(s, true);
        }
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        // Pas de pop-up publicitaire.
        s.setJavaScriptCanOpenWindowsAutomatically(false);
        s.setSupportMultipleWindows(false);
        cookies().setAcceptThirdPartyCookies(t.web, true);

        boolean early = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT);
        if (early) {
            // Le script est présent dans toutes les sous-pages (iframes) : la vidéo y est souvent.
            WebViewCompat.addDocumentStartJavaScript(t.web, detachScript, Collections.singleton("*"));
        }

        t.web.setWebViewClient(
            new WebViewClient() {
                @Override
                public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                    String url = request.getUrl().toString();
                    String scheme = request.getUrl().getScheme();
                    if (!("http".equals(scheme) || "https".equals(scheme))) {
                        return true;
                    }
                    if (request.isForMainFrame() && blockHttp && isHttp(url)) {
                        String https = upgrade(t, url);
                        if (https.equals(t.upgraded) && SystemClock.elapsedRealtime() - t.upgradedAt < 10000 && t.upgradedAt != 0) {
                            // Le site renvoie sans cesse vers sa version non chiffrée.
                            block(t, url, HTTP_TITLE, HTTP_TEXT);
                        } else {
                            t.upgraded = https;
                            t.upgradedAt = SystemClock.elapsedRealtime();
                            t.target = https;
                            view.loadUrl(https);
                        }
                        return true;
                    }
                    return false;
                }

                /** Dernier filet : aucune page principale en http ne passe, quel que soit le chemin. */
                @Override
                public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                    if (!request.isForMainFrame()) {
                        return null;
                    }
                    String url = request.getUrl().toString();
                    t.target = url;
                    if (!blockHttp || !isHttp(url)) {
                        return null;
                    }
                    ui(() -> block(t, url, HTTP_TITLE, HTTP_TEXT));
                    return new WebResourceResponse("text/html", "utf-8", new ByteArrayInputStream(new byte[0]));
                }

                @Override
                public void onPageStarted(WebView view, String url, Bitmap icon) {
                    if (!url.equals(t.blockedUrl)) {
                        unblock(t);
                    }
                }

                @Override
                public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
                    handler.cancel();
                    if (error.getUrl().equals(t.target)) {
                        block(t, error.getUrl(), "Connexion non sécurisée bloquée",
                            "Le certificat de ce site n'est pas valide : quelqu'un pourrait se faire passer pour lui.");
                    }
                }

                @RequiresApi(Build.VERSION_CODES.O_MR1)
                @Override
                public void onSafeBrowsingHit(WebView view, WebResourceRequest request, int threat, SafeBrowsingResponse response) {
                    // false : navigation privée, aucun rapport n'est envoyé.
                    response.backToSafety(false);
                    block(t, request.getUrl().toString(), "Site dangereux bloqué", threatText(threat));
                }

                @Override
                public void onPageFinished(WebView view, String url) {
                    if (!early) {
                        view.evaluateJavascript(detachScript, null);
                    }
                    send(t, t.detached ? "detach" : "attach");
                    state(id, "loaded", view.getTitle());
                }

                @Override
                public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                    if (!request.isForMainFrame() || t.blocked != null) {
                        return;
                    }
                    if (blockHttp && request.getUrl().toString().equals(t.upgraded)) {
                        block(t, t.upgraded, HTTP_TITLE, HTTP_TEXT);
                    } else {
                        state(id, "error", String.valueOf(error.getDescription()));
                    }
                }

                @Override
                public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                    recoverFromCrash();
                    return true;
                }
            }
        );

        t.web.setWebChromeClient(
            new WebChromeClient() {
                @Override
                public void onShowCustomView(View view, CustomViewCallback callback) {
                    closeFullscreen(t);
                    // Le « plein écran » du site remplit la fenêtre, pas toute la télé.
                    t.fullscreen = view;
                    t.fullscreenCallback = callback;
                    t.box.addView(view, new FrameLayout.LayoutParams(-1, -1));
                }

                @Override
                public void onHideCustomView() {
                    closeFullscreen(t);
                }

                @Override
                public void onPermissionRequest(PermissionRequest request) {
                    for (String r : request.getResources()) {
                        if (PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID.equals(r)) {
                            request.grant(new String[] { r });
                            return;
                        }
                    }
                    request.deny();
                }
            }
        );

        t.box.addView(t.web, new FrameLayout.LayoutParams(-1, -1));
        createBar(t);
        stage.addView(t.box);
        cursor.bringToFront();
        tiles.put(id, t);
        return t;
    }

    private void closeFullscreen(Tile t) {
        if (t.fullscreen == null) {
            return;
        }
        View view = t.fullscreen;
        WebChromeClient.CustomViewCallback callback = t.fullscreenCallback;
        t.fullscreen = null;
        t.fullscreenCallback = null;
        t.box.removeView(view);
        callback.onCustomViewHidden();
    }

    private void layoutAll() {
        for (Tile t : tiles.values()) {
            place(t);
        }
    }

    private void place(Tile t) {
        int sw = stage.getWidth();
        int sh = stage.getHeight();
        if (sw == 0 || sh == 0) {
            return; // layoutAll() sera rappelé dès que l'écran est mesuré
        }
        int left = (int) Math.round(t.x * sw);
        int top = (int) Math.round(t.y * sh);
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(
            (int) Math.round((t.x + t.w) * sw) - left,
            (int) Math.round((t.y + t.h) * sh) - top
        );
        p.leftMargin = left;
        p.topMargin = top;
        t.box.setLayoutParams(p);
        if (t == activeTile()) {
            // Fenêtre agrandie ou réduite pendant la navigation : le pointeur reste dedans.
            cursorX = Math.max(0, Math.min(p.width - 1, cursorX));
            cursorY = Math.max(0, Math.min(p.height - 1, cursorY));
            drawCursor(t);
        }
    }

    // ------------------------------------------------------------------ navigation privée

    private static boolean multiProfile() {
        return WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE);
    }

    /** Nouveau profil vierge ; ceux des sessions précédentes sont supprimés du disque. */
    private void newPrivateSession() {
        if (!multiProfile()) {
            return;
        }
        ProfileStore store = ProfileStore.getInstance();
        for (String name : store.getAllProfileNames()) {
            if (name.startsWith(PRIVATE)) {
                try {
                    store.deleteProfile(name);
                } catch (IllegalStateException e) {
                    // Encore chargé en mémoire : déjà vidé, il sera supprimé au prochain lancement.
                }
            }
        }
        profileName = PRIVATE + System.currentTimeMillis();
        store.getOrCreateProfile(profileName);
    }

    private CookieManager cookies() {
        return multiProfile() ? ProfileStore.getInstance().getOrCreateProfile(profileName).getCookieManager() : CookieManager.getInstance();
    }

    private void wipeAll() {
        stopCursor();
        for (Tile t : tiles.values()) {
            closeFullscreen(t);
            stage.removeView(t.box);
            t.web.stopLoading();
            t.web.clearCache(true);
            t.web.destroy();
        }
        tiles.clear();
        cookies().removeAllCookies(null);
        cookies().flush();
        if (multiProfile()) {
            ProfileStore.getInstance().getOrCreateProfile(profileName).getWebStorage().deleteAllData();
        } else {
            // Ancien moteur : profil commun, on épargne les réglages de l'interface.
            WebStorage storage = WebStorage.getInstance();
            storage.getOrigins((origins) -> {
                for (Object origin : origins.keySet()) {
                    if (!String.valueOf(origin).contains("//localhost")) {
                        storage.deleteOrigin(String.valueOf(origin));
                    }
                }
            });
        }
    }

    // ------------------------------------------------------------------ sécurité

    private static final String HTTP_TITLE = "Site non sécurisé bloqué";
    private static final String HTTP_TEXT =
        "Ce site n'est pas disponible en https : ce que vous y faites pourrait être lu ou modifié. " +
        "Le réglage se trouve sur la page admin.";

    private static boolean isHttp(String url) {
        return url.regionMatches(true, 0, "http://", 0, 7);
    }

    private String upgrade(Tile t, String url) {
        String https = "https://" + url.substring(7);
        if (t.upgraded.isEmpty()) {
            t.upgraded = https;
            t.upgradedAt = 0; // premier essai : un seul renvoi vers http reste permis
        }
        return https;
    }

    private void applyMixedContent(Tile t) {
        t.web.getSettings().setMixedContentMode(
            blockHttp ? WebSettings.MIXED_CONTENT_NEVER_ALLOW : WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        );
    }

    private static String threatText(int threat) {
        switch (threat) {
            case WebViewClient.SAFE_BROWSING_THREAT_MALWARE:
                return "Google signale que ce site peut installer un virus.";
            case WebViewClient.SAFE_BROWSING_THREAT_PHISHING:
                return "Google signale que ce site cherche à voler des mots de passe ou des données.";
            case WebViewClient.SAFE_BROWSING_THREAT_UNWANTED_SOFTWARE:
                return "Google signale que ce site propose des logiciels indésirables.";
            default:
                return "Google signale ce site comme dangereux.";
        }
    }

    private void block(Tile t, String url, String title, String text) {
        unblock(t);
        t.blockedUrl = url;
        LinearLayout panel = new LinearLayout(getActivity());
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setGravity(Gravity.CENTER);
        panel.setPadding(dp(20), dp(BAR), dp(20), dp(6));
        panel.setBackgroundColor(0xFF5A1414);
        panel.setClickable(true); // la page dessous ne reçoit aucun clic
        String host = android.net.Uri.parse(url).getHost();
        panel.addView(blockedText(title, 18, true));
        panel.addView(blockedText(host == null ? "" : host, 14, true));
        panel.addView(blockedText(text, 12, false));
        TextView back = blockedText("Retour", 14, true);
        back.setTextColor(0xFF14171C);
        back.setBackgroundColor(0xFFFFB300);
        back.setPadding(dp(18), dp(6), dp(18), dp(6));
        back.setFocusable(false);
        back.setOnClickListener((v) -> {
            if (!goBack(t)) key("home");
        });
        panel.addView(back, new LinearLayout.LayoutParams(-2, -2));
        t.blocked = panel;
        t.box.addView(panel, t.box.indexOfChild(t.bar), new FrameLayout.LayoutParams(-1, -1));
    }

    private TextView blockedText(String text, int size, boolean bold) {
        TextView v = new TextView(getActivity());
        v.setText(text);
        v.setTextSize(size);
        v.setTextColor(0xFFF2EFE9);
        v.setGravity(Gravity.CENTER);
        v.setPadding(0, 0, 0, dp(6));
        if (bold) v.setTypeface(null, android.graphics.Typeface.BOLD);
        return v;
    }

    private void unblock(Tile t) {
        if (t.blocked != null) {
            t.box.removeView(t.blocked);
        }
        t.blocked = null;
        t.blockedUrl = "";
    }

    /** Page précédente ; faux s'il n'y en a pas. */
    private boolean goBack(Tile t) {
        if (t.blocked != null) {
            String current = t.web.getUrl();
            boolean stillGood = current != null && current.startsWith("http") && !current.equals(t.blockedUrl);
            if (!stillGood && !t.web.canGoBack()) {
                return false;
            }
            unblock(t);
            if (stillGood) {
                return true; // la page bloquée n'a jamais remplacé celle-ci
            }
        }
        if (!t.web.canGoBack()) {
            return false;
        }
        t.upgraded = "";
        t.web.goBack();
        return true;
    }

    // ------------------------------------------------------------------ barre de navigation

    private void createBar(Tile t) {
        t.bar = new LinearLayout(getActivity());
        t.bar.setBackgroundColor(0xFF14171C);
        t.bar.setVisibility(View.GONE);
        barButton(t, "Retour", () -> goBack(t));
        barButton(t, "Google", () -> key("home"));
        t.incrust = barButton(t, "Incrustation", () -> key("incrust"));
        barButton(t, "Agrandir", () -> key("zoom"));
        barButton(t, "Menu", () -> key("menu"));
        t.box.addView(t.bar, new FrameLayout.LayoutParams(-1, dp(BAR)));
    }

    private TextView barButton(Tile t, String text, Runnable run) {
        TextView b = new TextView(getActivity());
        b.setText(text);
        b.setTextColor(0xFFF2EFE9);
        b.setTextSize(12);
        b.setSingleLine(true);
        b.setGravity(Gravity.CENTER);
        b.setFocusable(false);
        b.setOnClickListener((v) -> run.run());
        // Largeur proportionnelle au texte : la barre tient aussi dans un petit encart.
        t.bar.addView(b, new LinearLayout.LayoutParams(0, -1, text.length() + 2));
        return b;
    }

    private void showBar(Tile t, boolean visible) {
        t.bar.setVisibility(visible ? View.VISIBLE : View.GONE);
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(-1, -1);
        p.topMargin = visible ? dp(BAR) : 0;
        t.web.setLayoutParams(p);
    }

    /** Le bouton Incrustation s'allume quand la page contient une vidéo. */
    private final Runnable watchVideo = new Runnable() {
        @Override
        public void run() {
            Tile t = activeTile();
            if (t == null) {
                return;
            }
            t.web.evaluateJavascript(HAS_VIDEO, (found) -> {
                boolean video = "true".equals(found);
                t.incrust.setBackgroundColor(video ? 0xFFFFB300 : Color.TRANSPARENT);
                t.incrust.setTextColor(video ? 0xFF14171C : 0xFFF2EFE9);
            });
            stage.postDelayed(this, 1000);
        }
    };

    private Tile activeTile() {
        return cursorTile == null ? null : tiles.get(cursorTile);
    }

    private void setMuted(Tile t, boolean muted) {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MUTE_AUDIO)) {
            WebViewCompat.setAudioMuted(t.web, muted);
        } else {
            send(t, muted ? "mute" : "unmute");
        }
    }

    private void send(Tile t, String command) {
        t.web.evaluateJavascript("window.postMessage({__mv:" + JSONObject.quote(command) + "},'*')", null);
    }

    private void sendAll(String command) {
        ui(() -> {
            for (Tile t : tiles.values()) {
                send(t, command);
            }
        });
    }

    private void state(String id, String state, String text) {
        JSObject data = new JSObject();
        data.put("id", id);
        data.put("state", state);
        data.put("text", text);
        notifyListeners("state", data);
    }

    // ------------------------------------------------------------------ télécommande

    boolean handleKey(KeyEvent e) {
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        int code = e.getKeyCode();

        if (code == KeyEvent.KEYCODE_BACK) {
            if (!down && !e.isCanceled()) {
                Tile open = activeTile();
                if (open != null && open.fullscreen != null) {
                    closeFullscreen(open);
                } else if (open != null && goBack(open)) {
                    // page précédente affichée
                } else if (cursorTile != null) {
                    stopCursor();
                    key("pointerEnd");
                } else {
                    key("back");
                }
            }
            return true;
        }
        if (code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || code == KeyEvent.KEYCODE_MEDIA_PLAY || code == KeyEvent.KEYCODE_MEDIA_PAUSE) {
            if (down && e.getRepeatCount() == 0) {
                key("playpause");
            }
            return true;
        }

        Tile t = cursorTile == null ? null : tiles.get(cursorTile);
        if (t == null) {
            return false;
        }
        // Clavier physique : Entrée valide le texte que l'on vient de taper.
        if (code == KeyEvent.KEYCODE_ENTER && typing) {
            return false;
        }
        float step = dp(Math.min(6 + e.getRepeatCount() * 2, 28));
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (down) moveCursor(t, -step, 0);
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (down) moveCursor(t, step, 0);
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                if (down) moveCursor(t, 0, -step);
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (down) moveCursor(t, 0, step);
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                if (down) {
                    if (e.getRepeatCount() == 0) {
                        longPress = false;
                    } else if (!longPress) {
                        longPress = true;
                        key("menu");
                    }
                } else if (!longPress) {
                    tap(t);
                }
                return true;
            case KeyEvent.KEYCODE_MENU:
                if (!down) key("menu");
                return true;
            default:
                if (down && e.isPrintingKey()) typing = true;
                return false;
        }
    }

    /** Souris ou écran tactile : pendant la navigation, le geste va à la page et non à l'interface. */
    boolean handleTouch(MotionEvent e) {
        Tile t = activeTile();
        if (t == null) {
            boolean swallow = touching;
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN || e.getActionMasked() == MotionEvent.ACTION_UP) {
                touching = false;
            }
            return swallow && e.getActionMasked() != MotionEvent.ACTION_DOWN;
        }
        int[] at = new int[2];
        t.box.getLocationInWindow(at);
        float x = e.getX() - at[0];
        float y = e.getY() - at[1];
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
            touching = true;
            if (x < 0 || y < 0 || x >= t.box.getWidth() || y >= t.box.getHeight()) {
                stopCursor();
                key("pointerEnd");
                return true;
            }
            typing = false;
        }
        cursorX = Math.max(0, Math.min(t.box.getWidth() - 1, x));
        cursorY = Math.max(0, Math.min(t.box.getHeight() - 1, y));
        drawCursor(t);
        MotionEvent copy = MotionEvent.obtain(e);
        copy.offsetLocation(-at[0], -at[1]);
        t.box.dispatchTouchEvent(copy);
        copy.recycle();
        return true;
    }

    private void key(String name) {
        JSObject data = new JSObject();
        data.put("key", name);
        notifyListeners("key", data);
    }

    private void moveCursor(Tile t, float dx, float dy) {
        float ny = cursorY + dy;
        // Au bord haut ou bas, on fait défiler la page.
        if (ny < 0 || ny > t.box.getHeight()) {
            t.web.evaluateJavascript("window.scrollBy(0," + (dy > 0 ? 90 : -90) + ")", null);
        }
        cursorX = Math.max(0, Math.min(t.box.getWidth() - 1, cursorX + dx));
        cursorY = Math.max(0, Math.min(t.box.getHeight() - 1, ny));
        drawCursor(t);
    }

    private void drawCursor(Tile t) {
        FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) t.box.getLayoutParams();
        cursor.setTranslationX(p.leftMargin + cursorX - dp(9));
        cursor.setTranslationY(p.topMargin + cursorY - dp(9));
    }

    private void tap(Tile t) {
        typing = false;
        float x = cursorX;
        float y = cursorY;
        long start = SystemClock.uptimeMillis();
        touch(t, start, start, MotionEvent.ACTION_DOWN, x, y);
        stage.postDelayed(() -> touch(t, start, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y), 70);
    }

    private void touch(Tile t, long start, long now, int action, float x, float y) {
        MotionEvent ev = MotionEvent.obtain(start, now, action, x, y, 0);
        ev.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        t.box.dispatchTouchEvent(ev);
        ev.recycle();
    }

    private void stopCursor() {
        Tile t = cursorTile == null ? null : tiles.get(cursorTile);
        cursorTile = null;
        cursor.setVisibility(View.GONE);
        if (t != null) {
            showBar(t, false);
            t.web.clearFocus();
            t.web.setFocusable(false);
            t.web.setFocusableInTouchMode(false);
        }
        stage.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        getBridge().getWebView().requestFocus();
    }

    // ------------------------------------------------------------------ outils

    private static final String HAS_VIDEO = "!!(window.__mvHasVideo&&window.__mvHasVideo())";

    private static final String HEAD =
        "<!doctype html><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'>" +
        "<meta name=referrer content=strict-origin-when-cross-origin>" +
        "<style>html,body{margin:0;height:100%;background:#000;overflow:hidden;color:#ccc;font:14px sans-serif}" +
        "video,iframe{position:fixed;inset:0;width:100%;height:100%;border:0;object-fit:contain}" +
        "p{position:fixed;inset:0;margin:auto;height:3em;text-align:center}</style>";

    private static String videoHtml(String url) {
        return (
            HEAD +
            "<p id=m hidden>Lecture impossible : lien expir&eacute; ou format non pris en charge.</p>" +
            "<video autoplay playsinline src=\"" + attr(url) + "\" " +
            "onerror=\"this.hidden=true;document.getElementById('m').hidden=false\"></video>"
        );
    }

    private static String attr(String s) {
        return s.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private String readAsset(String name) {
        try (InputStream in = getContext().getAssets().open(name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    private int dp(int v) {
        return Math.round(v * getContext().getResources().getDisplayMetrics().density);
    }

    private void ui(Runnable r) {
        getActivity().runOnUiThread(r);
    }
}
