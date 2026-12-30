package dev.lightmao.remote;

import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.media.*;
import android.media.audiofx.AcousticEchoCanceler;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Base64;
import android.view.*;
import android.widget.*;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

// The desktop owns the service connection. Capture and playback stay on the phone.
final class VoiceChat extends Dialog {
    private final Remote host;
    private final boolean dictate;
    private final Consumer<String> insert;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker;
    private final TextView status, heard, reply, mute, interrupt;
    private final AtomicBoolean cancel = new AtomicBoolean();
    private final AudioManager audio;
    private final AudioAttributes attributes = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
    private final AudioFocusRequest focus;
    private volatile boolean closed, muted;
    private AudioRecord recorder;
    private AudioTrack player;
    private AcousticEchoCanceler echo;
    private final ArrayDeque<byte[]> playback = new ArrayDeque<>();
    private int cursor, queued;

    VoiceChat(MaoActivity a, Remote host, ExecutorService worker, boolean dictate, Consumer<String> insert) {
        super(a);
        this.host = host;
        this.worker = worker;
        this.dictate = dictate;
        this.insert = insert;
        audio = a.getSystemService(AudioManager.class);
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(attributes)
                .setOnAudioFocusChangeListener(change -> {
                    if (change < 0 && !closed) dismiss();
                }, ui).build();
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout panel = a.layout(true);
        panel.setGravity(Gravity.CENTER_HORIZONTAL);
        panel.setPadding(a.dp(20), a.dp(20), a.dp(20), a.dp(20));
        panel.setBackground(a.box(a.paper, 26));
        ImageView avatar = a.icon(R.drawable.assistant_coral, a.ink, 60);
        avatar.clearColorFilter();
        panel.addView(avatar);
        a.add(panel, a.centered(dictate ? "语音输入" : "与轻喵语音聊天", 18, a.ink, true), 8);
        status = a.centered("正在连接…", 14, a.muted, false);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        a.add(panel, status, 6);
        heard = a.centered(dictate ? "说完后可编辑文字，再手动发送" : "通话不会发送到项目会话", 15, a.muted, false);
        reply = a.centered("", 16, a.ink, false);
        heard.setMaxLines(3);
        reply.setMaxLines(5);
        a.add(panel, heard, 16);
        a.add(panel, reply, 8);
        LinearLayout controls = a.layout(false);
        mute = a.button("静音", R.drawable.ic_mic, false, this::toggleMute);
        interrupt = a.button("打断", R.drawable.ic_stop, false, () -> {
            cancel.set(true);
            flush();
        });
        mute.setEnabled(false);
        interrupt.setEnabled(false);
        a.flex(controls, mute);
        controls.addView(new Space(a), a.dp(10), 1);
        a.flex(controls, interrupt);
        if (!dictate) a.add(panel, controls, 18);
        a.add(panel, a.button(dictate ? "取消" : "结束通话", 0, true, this::dismiss), 12);
        ScrollView area = new ScrollView(a);
        area.addView(panel);
        setContentView(area);
        getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        getWindow().setGravity(Gravity.BOTTOM);
        getWindow().setLayout(-1, -2);
        setCanceledOnTouchOutside(false);
    }

    @Override protected void onStart() {
        super.onStart();
        worker.submit(this::runCall);
    }

    @Override protected void onStop() {
        closed = true;
        // Do not leave the microphone open while waiting for an in-flight request.
        releaseAudio();
        super.onStop();
    }

    private void toggleMute() {
        muted = !muted;
        mute.setText(muted ? "取消静音" : "静音");
        status.setText(muted ? "麦克风已静音" : "正在听");
        setRecording(!muted);
    }

    private synchronized void setRecording(boolean on) {
        if (recorder == null || closed) return;
        try {
            if (on) recorder.startRecording();
            else recorder.stop();
        } catch (IllegalStateException e) {
            dismiss();
        }
    }

    private synchronized void initAudio() throws Remote.Failure {
        if (closed) return;
        int min = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (min <= 0) throw new Remote.Failure("设备不支持语音录制");
        recorder = new AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, 16000,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, 64000));
        if (recorder.getState() != AudioRecord.STATE_INITIALIZED)
            throw new Remote.Failure("无法使用麦克风，请检查权限或关闭其他通话");
        if (!dictate) {
            if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
                throw new Remote.Failure("无法播放语音，请结束其他通话后重试");
            if (AcousticEchoCanceler.isAvailable()) {
                echo = AcousticEchoCanceler.create(recorder.getAudioSessionId());
                if (echo != null) echo.setEnabled(true);
            }
            AudioFormat format = new AudioFormat.Builder().setSampleRate(24000)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build();
            int buffer = AudioTrack.getMinBufferSize(24000, AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT);
            player = new AudioTrack.Builder().setAudioAttributes(attributes).setAudioFormat(format)
                    .setBufferSizeInBytes(Math.max(buffer, 48000)).build();
            player.play();
        }
        recorder.startRecording();
        if (recorder.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING)
            throw new Remote.Failure("无法开始录音");
        ui.post(() -> {
            if (closed) return;
            mute.setEnabled(true);
            interrupt.setEnabled(true);
            status.setText("正在听");
        });
    }

    private synchronized int capture(byte[] data) throws Remote.Failure {
        if (closed || muted || recorder == null) return 0;
        int count = recorder.read(data, 0, data.length, AudioRecord.READ_NON_BLOCKING);
        if (count < 0) throw new Remote.Failure("麦克风已停止，请重试");
        return count;
    }

    private synchronized void flush() {
        playback.clear();
        queued = cursor = 0;
        if (player == null) return;
        player.pause();
        player.flush();
        player.play();
    }

    private synchronized void play(byte[] bytes) throws Remote.Failure {
        if (closed || player == null) return;
        if (bytes != null && bytes.length > 0) {
            if ((bytes.length & 1) != 0 || (queued += bytes.length) > 4 * 1024 * 1024)
                throw new Remote.Failure("语音播放延迟过高，请重新连接");
            playback.add(bytes);
        }
        while (!playback.isEmpty()) {
            byte[] data = playback.peek();
            int n = player.write(data, cursor, data.length - cursor, AudioTrack.WRITE_NON_BLOCKING);
            if (n < 0) throw new Remote.Failure("语音播放失败");
            if (n == 0) return;
            queued -= n;
            cursor += n;
            if (cursor == data.length) {
                playback.remove();
                cursor = 0;
            }
        }
    }

    private synchronized void releaseAudio() {
        if (recorder != null) {
            if (echo != null) echo.release();
            recorder.release();
            recorder = null;
            if (!dictate) audio.abandonAudioFocusRequest(focus);
        }
        if (player != null) {
            player.pause();
            player.flush();
            player.release();
            player = null;
        }
        playback.clear();
    }

    private void runCall() {
        String id = null;
        try {
            if (closed) return;
            id = host.call("voice", "op", "start", "mode", dictate ? "dictate" : "chat").getString("id");
            boolean ready = false;
            byte[] data = new byte[32000];
            while (!closed) {
                long start = SystemClock.elapsedRealtime();
                int count = capture(data);
                boolean interrupting = cancel.getAndSet(false);
                JSONObject frame = host.call("voice", "op", "frame", "id", id,
                        "data", Base64.encodeToString(data, 0, count, Base64.NO_WRAP),
                        "muted", muted ? "1" : "0", "cancel", interrupting ? "1" : "0");
                if (closed) break;
                if (!ready && frame.getBoolean("ready")) {
                    ready = true;
                    initAudio();
                }
                JSONArray events = frame.getJSONArray("events");
                for (int i = 0; i < events.length() && !closed; i++) {
                    JSONObject event = events.getJSONObject(i);
                    String text = event.optString("text");
                    switch (event.getString("type")) {
                        case "audio" -> {
                            if (!interrupting && !cancel.get()) play(Base64.decode(event.getString("data"), Base64.DEFAULT));
                        }
                        case "interrupt" -> flush();
                        case "status" -> ui.post(() -> { if (!muted && !closed) status.setText(text); });
                        case "assistant" -> ui.post(() -> { if (!closed) reply.setText(text); });
                        case "user" -> {
                            if (dictate && event.optBoolean("final") && !text.trim().isEmpty()) {
                                ui.post(() -> {
                                    if (closed) return;
                                    insert.accept(text);
                                    dismiss();
                                });
                                return;
                            }
                            ui.post(() -> { if (!closed) heard.setText(text); });
                        }
                    }
                }
                play(null);
                long pause = 100 - (SystemClock.elapsedRealtime() - start);
                if (pause > 0) Thread.sleep(pause);
            }
        } catch (Exception e) {
            ui.post(() -> {
                if (closed) return;
                String message = e instanceof Remote.Failure ? e.getMessage() : "语音连接中断，请检查网络或麦克风权限";
                status.setText(message);
                mute.setEnabled(false);
                interrupt.setEnabled(false);
            });
        } finally {
            releaseAudio();
            if (id != null) {
                try { host.call("voice", "op", "end", "id", id); } catch (Exception ignored) {}
            }
        }
    }
}
