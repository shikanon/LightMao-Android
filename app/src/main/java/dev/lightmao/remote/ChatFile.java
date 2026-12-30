package dev.lightmao.remote;

import android.content.ContentResolver;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.util.Base64;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

final class ChatFile {
    static final int LIMIT = 8;
    static final long MAX_BYTES = 64L * 1024 * 1024;
    final Uri uri;
    final String name, mime;
    final long size;

    private ChatFile(ContentResolver resolver, Uri uri) throws Remote.Failure {
        if (!"content".equals(uri.getScheme())) throw new Remote.Failure("请从系统文件选择器选择文件");
        this.uri = uri;
        String title = null;
        long bytes = -1;
        String[] columns = {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        try (Cursor c = resolver.query(uri, columns, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int n = c.getColumnIndex(columns[0]), s = c.getColumnIndex(columns[1]);
                if (n >= 0) title = c.getString(n);
                if (s >= 0 && !c.isNull(s)) bytes = c.getLong(s);
            }
            String type = resolver.getType(uri);
            mime = type == null ? "application/octet-stream" : type;
        } catch (RuntimeException e) {
            throw new Remote.Failure("无法读取附件信息，请重新选择");
        }
        if (bytes == 0) throw new Remote.Failure("不能添加空文件");
        size = bytes;
        if (title == null || title.trim().isEmpty()) title = "附件";
        title = title.replaceAll("[\\\\/\\p{Cntrl}]", "_");
        name = title.length() > 180 ? title.substring(0, 180) : title;
    }

    static ArrayList<ChatFile> select(ContentResolver resolver, Intent data, List<ChatFile> current)
            throws Remote.Failure {
        LinkedHashSet<Uri> uris = new LinkedHashSet<>();
        if (data.getData() != null) uris.add(data.getData());
        if (data.getClipData() != null)
            for (int i = 0; i < data.getClipData().getItemCount(); i++)
                uris.add(data.getClipData().getItemAt(i).getUri());
        uris.remove(null);
        long bytes = 0;
        for (ChatFile file : current) {
            uris.remove(file.uri);
            bytes += Math.max(0, file.size);
        }
        if (uris.size() + current.size() > LIMIT) throw new Remote.Failure("一条消息最多添加 8 个附件");
        ArrayList<ChatFile> files = new ArrayList<>(current);
        for (Uri uri : uris) {
            ChatFile file = new ChatFile(resolver, uri);
            if (file.size > MAX_BYTES - bytes) throw new Remote.Failure("附件合计不能超过 64 MiB");
            bytes += Math.max(0, file.size);
            files.add(file);
        }
        return files;
    }

    // One 64 KiB block fits within the paired relay's 100,000 byte request limit.
    static String upload(ContentResolver resolver, Remote host, String session, List<ChatFile> files,
                         AtomicBoolean uploading, Consumer<String> progress) throws Exception {
        String token = "";
        byte[] buf = new byte[65536];
        long total = 0;
        for (int i = 0; i < files.size(); i++) {
            ChatFile file = files.get(i);
            int offset = 0;
            try (InputStream raw = resolver.openInputStream(file.uri)) {
                if (raw == null) throw new IOException();
                BufferedInputStream in = new BufferedInputStream(raw);
                boolean last;
                do {
                    if (!uploading.get()) throw new Remote.Failure("已取消上传，附件保留在草稿中");
                    int length = 0;
                    while (length < buf.length) {
                        int n = in.read(buf, length, buf.length - length);
                        if (n < 0) break;
                        length += n;
                    }
                    in.mark(1);
                    last = in.read() == -1;
                    in.reset();
                    if (length == 0 || (total += length) > MAX_BYTES)
                        throw new Remote.Failure("请选择非空文件，附件合计不能超过 64 MiB");
                    if (last && file.size >= 0 && offset + length != file.size)
                        throw new Remote.Failure("文件大小已改变，请重新选择");
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                    String label = "正在上传 " + (i + 1) + "/" + files.size();
                    if (file.size > 0) label += " · " + (100L * offset / file.size) + "%";
                    progress.accept(label);
                    JSONObject ack;
                    try {
                        ack = host.call("upload", "session", session, "token", token,
                                "index", String.valueOf(i), "offset", String.valueOf(offset),
                                "name", file.name, "mime", file.mime, "last", last ? "1" : "0",
                                // URL-safe encoding avoids slash escaping in Android JSON.
                                "data", Base64.encodeToString(buf, 0, length, Base64.NO_WRAP | Base64.URL_SAFE));
                    } catch (Remote.Failure e) {
                        throw e;
                    } catch (Exception e) {
                        throw new Remote.Failure("附件传输中断，消息未发送，请检查网络后重试");
                    }
                    offset += length;
                    if (ack.optInt("offset", -1) != offset || ack.optString("token").isEmpty() ||
                            (!token.isEmpty() && !token.equals(ack.optString("token"))))
                        throw new Remote.Failure("未能确认附件，请重新发送");
                    token = ack.getString("token");
                } while (!last);
            } catch (Remote.Failure e) {
                throw e;
            } catch (IOException | SecurityException e) {
                throw new Remote.Failure("无法读取「" + file.name + "」，请重新选择");
            }
        }
        return token;
    }
}
