package dev.lightmao.remote;

import android.app.Dialog;
import android.graphics.*;
import android.graphics.pdf.PdfRenderer;
import android.media.MediaPlayer;
import android.os.*;
import android.util.Base64;
import android.view.*;
import android.widget.*;
import org.json.JSONObject;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.Locale;
import java.util.concurrent.ExecutorService;

// Only the tapped attachment is transferred. The private cache file lives with the dialog.
final class FilePreview extends Dialog {
    private final MaoActivity a;
    private final LinearLayout body;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final TextView status;
    private volatile boolean closed;
    private File file;
    private MediaPlayer audio;
    private VideoView video;
    private PdfRenderer pdf;
    private int page;

    FilePreview(MaoActivity a, String path, Runnable onClosed) {
        super(a, android.R.style.Theme_DeviceDefault_Dialog_NoActionBar);
        this.a = a;
        LinearLayout frame = a.layout(true);
        frame.setBackgroundColor(a.paper);
        frame.setPadding(a.dp(16), a.dp(8), a.dp(16), a.dp(18));
        LinearLayout bar = a.layout(false);
        a.flex(bar, a.line(path.substring(path.lastIndexOf('/') + 1), 17, a.ink, true));
        bar.addView(a.tool(R.drawable.ic_close, "关闭预览", this::dismiss));
        a.add(frame, bar, 0);
        body = a.layout(true);
        body.setGravity(Gravity.CENTER);
        frame.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        status = a.centered("正在从电脑读取…", 15, a.muted, false);
        a.add(body, status, 0);
        setContentView(frame);
        setOnDismissListener(d -> {
            closed = true;
            ui.removeCallbacksAndMessages(null);
            if (audio != null) audio.release();
            if (video != null) video.stopPlayback();
            if (pdf != null) pdf.close();
            if (file != null) file.delete();
            onClosed.run();
        });
    }

    void load(ExecutorService worker, Remote remote, String session, String message, String path) {
        show();
        int height = (int)(a.getResources().getDisplayMetrics().heightPixels * 0.82);
        if (path.matches("(?i).*\\.(wav|mp3|m4a|aac|ogg)")) height = Math.min(height, a.dp(300));
        getWindow().setLayout(-1, height);
        worker.submit(() -> {
            File temp = null;
            try {
                String ext = path.substring(path.lastIndexOf('.')).toLowerCase(Locale.ROOT);
                if (!ext.matches("\\.[a-z0-9]{1,10}")) throw new IOException();
                temp = File.createTempFile("preview-", ext, a.getCacheDir());
                try (FileOutputStream output = new FileOutputStream(temp)) {
                    int offset = 0, size = 0;
                    String token = "";
                    do {
                        if (closed || Thread.currentThread().isInterrupted()) return;
                        JSONObject chunk = remote.call("preview", "session", session, "message", message,
                                "path", path, "offset", String.valueOf(offset), "token", token);
                        if (offset == 0) {
                            size = chunk.getInt("size");
                            token = chunk.getString("token");
                        }
                        byte[] bytes = Base64.decode(chunk.getString("data"), Base64.DEFAULT);
                        if (size <= 0 || size > 64 * 1024 * 1024 || size != chunk.getInt("size")
                                || offset != chunk.getInt("offset") || !token.equals(chunk.getString("token"))
                                || bytes.length == 0 || offset + bytes.length > size) throw new IOException();
                        output.write(bytes);
                        offset += bytes.length;
                        int percent = (int)(offset * 100L / size);
                        ui.post(() -> status.setText("正在读取  " + percent + "%"));
                    } while (offset < size);
                }
                File ready = temp;
                ui.post(() -> {
                    if (closed || a.isDestroyed()) { ready.delete(); return; }
                    file = ready;
                    try {
                        display(ext);
                    } catch (Exception e) {
                        failure("无法预览此文件，请在电脑上打开");
                    }
                });
                temp = null;
            } catch (Exception e) {
                ui.post(() -> failure(e instanceof Remote.Failure ? e.getMessage() : "读取失败，请检查连接后重试"));
            } finally {
                if (temp != null) temp.delete();
            }
        });
    }

    private void failure(String message) {
        if (closed) return;
        body.removeAllViews();
        a.add(body, a.centered(message, 15, a.error, false), 0);
    }

    void pauseMedia() {
        if (audio != null && audio.isPlaying()) audio.pause();
        if (video != null && video.isPlaying()) video.pause();
    }

    private void display(String ext) throws Exception {
        body.removeAllViews();
        if (ext.matches("\\.(wav|mp3|m4a|aac|ogg)")) {
            player();
        } else if (ext.matches("\\.(mp4|mov|webm|qt)")) {
            video = new VideoView(a);
            MediaController controls = new MediaController(a);
            video.setMediaController(controls);
            video.setOnPreparedListener(p -> { video.seekTo(1); controls.show(0); });
            video.setOnErrorListener((p, what, extra) -> { failure("手机不支持此视频编码"); return true; });
            body.addView(video, new LinearLayout.LayoutParams(-1, -2));
            video.setVideoPath(file.getPath());
        } else if (ext.equals(".pdf")) {
            pdf = new PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY));
            pdfPage(0);
        } else if (ext.matches("\\.(png|jpg|jpeg|webp|gif)")) {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getPath(), opts);
            opts.inSampleSize = 1;
            while (Math.max(opts.outWidth, opts.outHeight) / opts.inSampleSize > 2400) opts.inSampleSize *= 2;
            opts.inJustDecodeBounds = false;
            Bitmap bitmap = BitmapFactory.decodeFile(file.getPath(), opts);
            if (bitmap == null) throw new IOException();
            ImageView image = new ImageView(a);
            image.setImageBitmap(bitmap);
            body.addView(image, -1, -1);
        } else {
            if (file.length() > 2 * 1024 * 1024) throw new IOException();
            String text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8)
                    .replaceFirst("^\uFEFF", "");
            ScrollView scroll = new ScrollView(a);
            LinearLayout doc = a.layout(true);
            if (ext.equals(".md") || ext.equals(".markdown")) {
                new MessageText(a, Collections.emptyList(), ignored -> {}).render(doc, text);
            } else {
                TextView v = a.text(text, 15, a.ink, false);
                v.setTextIsSelectable(true);
                a.add(doc, v, 0);
            }
            scroll.addView(doc);
            body.addView(scroll, -1, -1);
        }
    }

    private void pdfPage(int index) {
        body.removeAllViews();
        try (PdfRenderer.Page current = pdf.openPage(index)) {
            page = index;
            float scale = 2200f / Math.max(current.getWidth(), current.getHeight());
            Bitmap bitmap = Bitmap.createBitmap(Math.max(1, Math.round(current.getWidth() * scale)),
                    Math.max(1, Math.round(current.getHeight() * scale)), Bitmap.Config.ARGB_8888);
            bitmap.eraseColor(Color.WHITE);
            current.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
            ImageView image = new ImageView(a);
            image.setImageBitmap(bitmap);
            body.addView(image, new LinearLayout.LayoutParams(-1, 0, 1));
            LinearLayout bar = a.layout(false);
            bar.addView(a.button("上一页", 0, false, () -> { if (page > 0) pdfPage(page - 1); }));
            a.flex(bar, a.centered((page + 1) + " / " + pdf.getPageCount(), 14, a.ink, false));
            bar.addView(a.button("下一页", 0, false, () -> { if (page + 1 < pdf.getPageCount()) pdfPage(page + 1); }));
            a.add(body, bar, 8);
        } catch (RuntimeException e) {
            failure("无法显示此页");
        }
    }

    private static String time(int ms) {
        return String.format(Locale.ROOT, "%d:%02d", ms / 60000, ms / 1000 % 60);
    }

    private void player() throws IOException {
        audio = new MediaPlayer();
        audio.setAudioAttributes(new android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_MEDIA).build());
        audio.setDataSource(file.getPath());
        SeekBar seek = new SeekBar(a);
        seek.setContentDescription("播放进度");
        TextView clock = a.centered("正在加载音频…", 16, a.muted, false);
        TextView play = a.button("播放", 0, true, () -> {
            if (audio.isPlaying()) audio.pause();
            else audio.start();
        });
        play.setEnabled(false);
        seek.setEnabled(false);
        a.add(body, seek, 0);
        a.add(body, clock, 10);
        a.add(body, play, 24);
        audio.setOnErrorListener((p, what, extra) -> {
            ui.removeCallbacksAndMessages(null);
            failure("手机不支持此音频编码");
            return true;
        });
        audio.setOnPreparedListener(p -> {
            if (closed) return;
            seek.setMax(p.getDuration());
            seek.setEnabled(true);
            play.setEnabled(true);
            seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                public void onProgressChanged(SeekBar bar, int ms, boolean user) {
                    clock.setText(time(ms) + "  /  " + time(bar.getMax()));
                }
                public void onStartTrackingTouch(SeekBar bar) {}
                public void onStopTrackingTouch(SeekBar bar) { p.seekTo(bar.getProgress()); }
            });
            clock.setText(time(0) + "  /  " + time(p.getDuration()));
            ui.post(new Runnable() {
                public void run() {
                    if (closed) return;
                    if (!seek.isPressed()) seek.setProgress(p.getCurrentPosition());
                    String label = p.isPlaying() ? "暂停" : "播放";
                    if (!label.contentEquals(play.getText())) play.setText(label);
                    ui.postDelayed(this, 250);
                }
            });
        });
        audio.prepareAsync();
    }
}
