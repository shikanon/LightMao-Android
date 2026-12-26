package dev.lightmao.remote;

import org.json.JSONObject;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.cert.*;

import javax.net.ssl.*;

final class LanRemote extends Remote {
    private final URL endpoint;
    private final SSLSocketFactory sockets;
    private String token;

    LanRemote(String code) throws Exception {
        String[] parts = code.trim().split("\\|", -1);
        if (parts.length != 4
                || !parts[0].equals("LM1")
                || !parts[1].matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}:[0-9]{1,5}")
                || !parts[2].matches("[0-9a-f]{64}")
                || !parts[3].matches("[0-9a-f]{48}")) throw new Failure("请使用电脑端「手机遥控」生成的完整配对码");
        endpoint = new URL("https://" + parts[1] + "/v1");
        if (endpoint.getPort() < 1 || endpoint.getPort() > 65535) throw new Failure("端口无效");
        for (String octet : endpoint.getHost().split("\\."))
            if (Integer.parseInt(octet) > 255) throw new Failure("电脑地址无效");
        InetAddress ip = InetAddress.getByName(endpoint.getHost());
        if (!ip.isSiteLocalAddress() && !ip.isLoopbackAddress()) throw new Failure("仅支持局域网连接");
        byte[] pin = new byte[32];
        for (int i = 0; i < pin.length; i++)
            pin[i] = (byte) Integer.parseInt(parts[2].substring(i * 2, i * 2 + 2), 16);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, new TrustManager[] {new Pin(pin)}, null);
        sockets = context.getSocketFactory();
        token = parts[3];
        JSONObject result = call("pair");
        token = result.getString("token");
        computer = result.getString("computer");
    }

    private static final class Pin implements X509TrustManager {
        private final byte[] expected;

        Pin(byte[] expected) {
            this.expected = expected;
        }

        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }

        public void checkClientTrusted(X509Certificate[] chain, String type)
                throws CertificateException {
            throw new CertificateException();
        }

        public void checkServerTrusted(X509Certificate[] chain, String type)
                throws CertificateException {
            if (chain == null || chain.length == 0) throw new CertificateException();
            chain[0].checkValidity();
            try {
                byte[] actual = MessageDigest.getInstance("SHA-256").digest(chain[0].getEncoded());
                if (!MessageDigest.isEqual(expected, actual))
                    throw new CertificateException("配对信息不匹配");
            } catch (java.security.NoSuchAlgorithmException e) {
                throw new CertificateException(e);
            }
        }
    }

    @Override
    JSONObject call(String action, String... fields) throws Exception {
        JSONObject request = new JSONObject().put("action", action);
        for (int i = 0; i < fields.length; i += 2) request.put(fields[i], fields[i + 1]);
        HttpsURLConnection c = (HttpsURLConnection) endpoint.openConnection(Proxy.NO_PROXY);
        try {
            c.setSSLSocketFactory(sockets);
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(5000);
            c.setReadTimeout(23000);
            c.setRequestMethod("POST");
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("Authorization", "Bearer " + token);
            c.setDoOutput(true);
            byte[] bytes = request.toString().getBytes(StandardCharsets.UTF_8);
            c.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream out = c.getOutputStream()) {
                out.write(bytes);
            }
            int status = c.getResponseCode();
            if (status == 401) throw new Failure("配对已失效，请在电脑上重新开启");
            InputStream stream = status == 200 ? c.getInputStream() : c.getErrorStream();
            if (stream == null) throw new IOException();
            try (InputStream in = stream;
                    ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (out.size() + n > 6000000) throw new Failure("会话过大，请在电脑上查看");
                    out.write(buf, 0, n);
                }
                JSONObject result = new JSONObject(out.toString("UTF-8"));
                if (status != 200) throw new Failure(result.optString("error", "请求未完成，请在电脑上检查"));
                return result;
            }
        } finally {
            c.disconnect();
        }
    }
}
