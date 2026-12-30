package dev.lightmao.remote;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Arrays;
import java.util.concurrent.Executor;

import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.HttpsURLConnection;

final class InternetRemote extends Remote {
    private static final String SERVICE = "https://lightmao.tensorbytes.com/phone/v2/call";
    private static final String ALIAS = "lightmao.phone.session";
    private final String peer;
    private final SecretKey key;
    private final long until;
    private final ConnectivityManager connectivity;

    // The desktop can recreate a missing relay room after an outage.
    static final class RelayUnavailable extends IOException {
        final int status;

        RelayUnavailable(int status) {
            this.status = status;
        }
    }

    private InternetRemote(Context ctx, String peer, String hex, String name, long until)
            throws Failure {
        if (!peer.matches("[0-9a-f]{64}") || !hex.matches("[0-9a-f]{64}"))
            throw new Failure("公网配对码无效");
        this.peer = peer;
        connectivity = ctx.getApplicationContext().getSystemService(ConnectivityManager.class);
        byte[] raw = new byte[32];
        for (int i = 0; i < raw.length; i++)
            raw[i] = (byte) Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16);
        this.key = new SecretKeySpec(raw, "AES");
        computer = name;
        this.until = until;
    }

    static InternetRemote pairInternet(Context ctx, String code) throws Exception {
        String[] parts = code.split("\\|", -1);
        if (parts.length != 3) throw new Failure("请使用完整的公网配对码");
        InternetRemote invite = new InternetRemote(ctx, parts[1], parts[2], "", Long.MAX_VALUE);
        JSONObject session = invite.call("pair").put("peer", parts[1]);
        InternetRemote connected = from(ctx, session);
        try {
            byte[] encrypted =
                    encrypt(
                            storageKey(),
                            session.toString().getBytes(StandardCharsets.UTF_8),
                            new byte[0]);
            if (!prefs(ctx)
                    .edit()
                    .remove("position")
                    .putString("session", Base64.encodeToString(encrypted, Base64.NO_WRAP))
                    .commit()) throw new IOException();
        } catch (Exception failure) {
            try {
                connected.call("disconnect");
            } catch (Exception ignored) {
            }
            throw new Failure("无法安全保存公网连接，请检查设备存储并重新配对");
        }
        return connected;
    }

    private static InternetRemote from(Context ctx, JSONObject session) throws Exception {
        return new InternetRemote(
                ctx,
                session.getString("peer"),
                session.getString("key"),
                session.getString("computer"),
                session.getLong("until"));
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(ALIAS, Context.MODE_PRIVATE);
    }

    static synchronized void forget(Context ctx) {
        prefs(ctx).edit().remove("session").remove("position").apply();
    }

    // A resume pointer is optional. Never invalidate pairing if it cannot be read.
    @Override
    void remember(Context ctx, String project, String session, Executor worker) {
        super.remember(ctx, project, session, worker);
        worker.execute(() -> savePosition(ctx, project, session));
    }

    private void savePosition(Context ctx, String project, String session) {
        try {
            byte[] ids = new JSONArray().put(project).put(session).toString().getBytes(StandardCharsets.UTF_8);
            byte[] data = encrypt(storageKey(), ids, peer.getBytes(StandardCharsets.UTF_8));
            synchronized (InternetRemote.class) {
                if (prefs(ctx).contains("session"))
                    prefs(ctx).edit().putString("position", Base64.encodeToString(data, Base64.NO_WRAP)).apply();
            }
        } catch (Exception ignored) {
            prefs(ctx).edit().remove("position").apply();
        }
    }

    private void restorePosition(Context ctx) {
        String saved = prefs(ctx).getString("position", null);
        if (saved == null) return;
        try {
            byte[] raw = decrypt(storageKey(), Base64.decode(saved, Base64.NO_WRAP),
                    peer.getBytes(StandardCharsets.UTF_8));
            JSONArray ids = new JSONArray(new String(raw, StandardCharsets.UTF_8));
            lastProject = ids.getString(0);
            lastSession = ids.getString(1);
        } catch (Exception ignored) {
            prefs(ctx).edit().remove("position").apply();
        }
    }

    static InternetRemote restore(Context ctx) {
        String data = prefs(ctx).getString("session", null);
        if (data == null) return null;
        try {
            byte[] raw = decrypt(storageKey(), Base64.decode(data, Base64.NO_WRAP), new byte[0]);
            InternetRemote saved =
                    from(ctx, new JSONObject(new String(raw, StandardCharsets.UTF_8)));
            if (saved.until > System.currentTimeMillis()) {
                saved.restorePosition(ctx);
                return saved;
            }
        } catch (Exception ignored) {
        }
        forget(ctx);
        return null;
    }

    private static SecretKey storageKey() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias(ALIAS)) return (SecretKey) store.getKey(ALIAS, null);
        KeyGenerator generator = KeyGenerator.getInstance("AES", "AndroidKeyStore");
        generator.init(
                new KeyGenParameterSpec.Builder(
                                ALIAS,
                                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .build());
        return generator.generateKey();
    }

    // Binary envelope: 12-byte IV, ciphertext, 16-byte GCM tag.
    private static byte[] encrypt(SecretKey key, byte[] plain, byte[] aad) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, key);
        if (aad.length != 0) c.updateAAD(aad);
        byte[] iv = c.getIV();
        if (iv.length != 12) throw new IOException();
        byte[] result = Arrays.copyOf(iv, iv.length + c.getOutputSize(plain.length));
        c.doFinal(plain, 0, plain.length, result, iv.length);
        return result;
    }

    private static byte[] decrypt(SecretKey key, byte[] wire, byte[] aad) throws Exception {
        if (wire.length < 28) throw new IOException();
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, wire, 0, 12));
        if (aad.length != 0) c.updateAAD(aad);
        return c.doFinal(wire, 12, wire.length - 12);
    }

    @Override
    JSONObject call(String action, String... fields) throws Exception {
        long now = System.currentTimeMillis();
        if (now >= until) throw new Failure("公网配对已到期，请断开后重新扫码");
        JSONObject message = new JSONObject().put("action", action).put("time", now);
        for (int i = 0; i < fields.length; i += 2) message.put(fields[i], fields[i + 1]);
        byte[] wire =
                encrypt(
                        key,
                        message.toString().getBytes(StandardCharsets.UTF_8),
                        "LM2/request".getBytes(StandardCharsets.UTF_8));
        // Resolve DNS and reuse sockets only on the current default network.
        Network network = connectivity.getActiveNetwork();
        if (network == null) throw new IOException("Offline");
        HttpsURLConnection c = (HttpsURLConnection) network.openConnection(new URL(SERVICE));
        boolean read =
                action.equals("view") || action.equals("sessions") || action.equals("projects");
        try {
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(read ? 4000 : 8000);
            c.setReadTimeout(read ? 6500 : 31000);
            c.setRequestMethod("POST");
            c.setRequestProperty("Authorization", "Bearer " + peer);
            c.setRequestProperty("Content-Type", "application/octet-stream");
            c.setDoOutput(true);
            c.setFixedLengthStreamingMode(wire.length);
            try (OutputStream out = c.getOutputStream()) {
                out.write(wire);
            }
            int status = c.getResponseCode();
            if (status == 410 && action.equals("pair")) throw new Failure("配对码已失效，请重新扫码");
            if (status == 409 && !read) throw new Failure("上一项任务仍在同步，请稍后刷新");
            if (status == 410 || status == 409 || status == 408 || status == 429 || status >= 500)
                throw new RelayUnavailable(status);
            if (status == 401 || status == 403) throw new Failure("公网连接未获授权，请重新扫码");
            if (status != 200) throw new Failure("中继请求失败（" + status + "），请检查连接");
            try (InputStream in = c.getInputStream();
                    ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int n;
                while ((n = in.read(buffer)) != -1) {
                    if (out.size() + n > 6000000) throw new Failure("会话过大，请在电脑上查看");
                    out.write(buffer, 0, n);
                }
                ByteArrayOutputStream aad = new ByteArrayOutputStream();
                aad.write("LM2/response".getBytes(StandardCharsets.UTF_8));
                aad.write(wire, 0, 12);
                byte[] response = decrypt(key, out.toByteArray(), aad.toByteArray());
                JSONObject result = new JSONObject(new String(response, StandardCharsets.UTF_8));
                if (result.has("error")) throw new Failure(result.getString("error"));
                return result;
            }
        } catch (AEADBadTagException invalid) {
            throw new Failure("无法验证电脑回复，请使用新的配对码");
        } finally {
            c.disconnect();
        }
    }
}
