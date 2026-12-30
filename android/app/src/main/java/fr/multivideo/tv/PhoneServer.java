package fr.multivideo.tv;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Collections;

/**
 * Mini page web servie sur le réseau local : on y colle un lien depuis le téléphone.
 * Chaque envoi exige le code à 4 chiffres affiché sur la télé.
 */
class PhoneServer {

    interface Listener {
        void onLink(String url);
    }

    private static final int PORT = 8088;
    private static final int MAX_REQUEST = 16 * 1024;

    private final Listener listener;
    private final SecureRandom random = new SecureRandom();
    private volatile String pin;
    private int failures = 0;
    private volatile ServerSocket server;
    private volatile boolean stopped = false;

    PhoneServer(Listener listener) {
        this.listener = listener;
        newPin();
    }

    String pin() {
        return pin;
    }

    String address() {
        try {
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!n.isUp() || n.isLoopback()) continue;
                for (InetAddress a : Collections.list(n.getInetAddresses())) {
                    if (a instanceof Inet4Address && a.isSiteLocalAddress()) {
                        return "http://" + a.getHostAddress() + ":" + PORT;
                    }
                }
            }
        } catch (IOException ignored) {
            // pas de réseau
        }
        return "";
    }

    void start() {
        Thread thread = new Thread(this::run, "phone-server");
        thread.setDaemon(true);
        thread.start();
    }

    void stop() {
        stopped = true;
        try {
            if (server != null) server.close();
        } catch (IOException ignored) {
            // déjà fermé
        }
    }

    private void newPin() {
        pin = String.valueOf(1000 + random.nextInt(9000));
        failures = 0;
    }

    private void run() {
        try (ServerSocket s = new ServerSocket(PORT)) {
            server = s;
            while (!stopped) {
                try (Socket c = s.accept()) {
                    c.setSoTimeout(3000);
                    handle(c);
                } catch (IOException | RuntimeException ignored) {
                    // requête invalide ou coupée : on passe à la suivante
                }
            }
        } catch (IOException ignored) {
            // port occupé ou serveur arrêté
        }
    }

    private void handle(Socket c) throws IOException {
        InputStream in = c.getInputStream();
        String head = readHead(in);
        if (!head.startsWith("POST ")) {
            reply(c, "200 OK", page("", ""));
            return;
        }
        int length = 0;
        for (String line : head.split("\r\n")) {
            if (line.toLowerCase(java.util.Locale.ROOT).startsWith("content-length:")) {
                length = Integer.parseInt(line.substring(15).trim());
            }
        }
        if (length <= 0 || length > MAX_REQUEST) {
            reply(c, "400 Bad Request", page("Lien trop long ou vide.", ""));
            return;
        }
        byte[] body = new byte[length];
        int read = 0;
        while (read < length) {
            int n = in.read(body, read, length - read);
            if (n < 0) return;
            read += n;
        }
        String url = "";
        String code = "";
        for (String pair : new String(body, StandardCharsets.UTF_8).split("&")) {
            int eq = pair.indexOf('=');
            if (eq < 0) continue;
            String value = URLDecoder.decode(pair.substring(eq + 1), "UTF-8").trim();
            if (pair.startsWith("url=")) url = value;
            if (pair.startsWith("pin=")) code = value;
        }
        if (!code.equals(pin)) {
            if (++failures >= 10) newPin();
            reply(c, "403 Forbidden", page("Code incorrect : regardez le code sur la télé.", ""));
            return;
        }
        failures = 0;
        listener.onLink(url);
        reply(c, "200 OK", page("Lien envoyé à la télé.", code));
    }

    private String readHead(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        int b;
        while ((b = in.read()) >= 0) {
            sb.append((char) b);
            if (sb.length() > MAX_REQUEST) throw new IOException("trop long");
            if (b == '\n' && sb.toString().endsWith("\r\n\r\n")) break;
        }
        return sb.toString();
    }

    private void reply(Socket c, String status, String html) throws IOException {
        byte[] body = html.getBytes(StandardCharsets.UTF_8);
        OutputStream out = c.getOutputStream();
        out.write(
            ("HTTP/1.1 " + status + "\r\nContent-Type: text/html; charset=utf-8\r\nCache-Control: no-store\r\n" +
                "Content-Length: " + body.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.UTF_8)
        );
        out.write(body);
        out.flush();
    }

    /** {@code code} n'est jamais que le code déjà vérifié, donc quatre chiffres. */
    private String page(String message, String code) {
        return (
            "<!doctype html><html lang=fr><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'>" +
            "<title>MultiVideo TV</title><style>body{font:17px system-ui;margin:0;padding:24px;background:#14171c;color:#f2efe9}" +
            "label{display:block;margin:18px 0 6px}input,button{box-sizing:border-box;width:100%;padding:14px;font:inherit;border-radius:8px;border:1px solid #59606b;background:#20252c;color:inherit}" +
            "button{margin-top:24px;background:#ffb300;color:#14171c;border:0;font-weight:700}output{display:block;min-height:1.5em;color:#ffb300}</style>" +
            "<h1>Envoyer une vidéo à la télé</h1><output>" + message + "</output><form method=post action=/>" +
            "<label for=u>Recherche Google ou lien</label><input id=u name=url type=text required autocomplete=off autocapitalize=off>" +
            "<label for=p>Code affiché sur la télé</label><input id=p name=pin inputmode=numeric required maxlength=4 value='" + code + "'>" +
            "<button>Ouvrir sur la télé</button></form></html>"
        );
    }
}
