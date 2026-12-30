package dev.lightmao.remote;

import android.Manifest;
import android.app.*;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.drawable.*;
import android.net.ConnectivityManager;
import android.net.Network;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.view.inputmethod.InputMethodManager;
import android.os.*;
import android.text.*;
import android.view.*;
import android.widget.*;

import org.json.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLPeerUnverifiedException;

public class MainActivity extends MaoActivity {
    private TextView detail;
    private ImageButton action, attach, microphone;
    private LinearLayout chips;
    private HorizontalScrollView fileStrip;
    private final HashMap<String, ArrayList<ChatFile>> attachments = new HashMap<>();
    private VoiceChat voice;
    private AtomicBoolean upload;
    private boolean dictate;
    private ConversationPicker picker;
    private final HashMap<String, String> drafts = new HashMap<>();
    // Only InternetRemote persists a session, encrypted with Android Keystore.
    private static Remote remote;
    private String version = "";
    private int reconnectDelay = 1000;
    private Runnable pendingRead;
    private boolean unconfirmedWrite;
    private ConnectivityManager.NetworkCallback networkCallback;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private int page;
    private boolean active, loading, writing;
    private String project, projectName, session, run = "", snapshot = "";
    private LinearLayout root, list;
    private ScrollView scroll;
    private TextView status;
    private EditText input;
    private DecisionCard decision;
    private FilePreview preview;
    private final Runnable poll =
            () -> {
                if (active && session != null) readSession();
            };

    private void retryRead() {
        if (active && !loading && !writing && pendingRead != null) pendingRead.run();
    }

    private final Runnable retry = this::retryRead;

    private String scheduleRetry(Exception error, Runnable read) {
        ui.removeCallbacks(poll);
        pendingRead = read;
        if (active) ui.postDelayed(retry, reconnectDelay);
        reconnectDelay = Math.min(15000, reconnectDelay * 2);
        if (error instanceof InternetRemote.RelayUnavailable relay) {
            if (relay.status == 409) return "上一项请求仍在同步，稍后自动刷新…";
            if (relay.status == 410)
                return reconnectDelay < 15000 ? "暂时联系不上电脑，正在重连…"
                        : "仍在重连，请确认电脑在线。若轻喵已重启或关闭连接，请断开后重新扫码。";
            return "中继暂不可用，正在重连…";
        }
        return "网络中断，正在重连电脑…";
    }

    // Keep drafts in memory across theme changes, never in saved-state storage.
    private static class Workspace {
        Remote host;
        String project, projectName, session;
        HashMap<String, String> drafts;
        HashMap<String, ArrayList<ChatFile>> attachments;
    }

    @Override
    public Object onRetainNonConfigurationInstance() {
        if (remote == null || writing) return null;
        rememberDraft();
        Workspace w = new Workspace();
        w.host = remote;
        w.project = project;
        w.projectName = projectName;
        w.session = session;
        w.drafts = drafts;
        w.attachments = attachments;
        return w;
    }

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        if (getLastNonConfigurationInstance() instanceof Workspace w && w.host == remote) {
            project = w.project;
            projectName = w.projectName;
            drafts.putAll(w.drafts);
            attachments.putAll(w.attachments);
            conversation(w.session);
        } else if (remote != null) conversation(null);
        else {
            pairing();
            request(
                    true,
                    () -> InternetRemote.restore(getApplicationContext()),
                    saved -> {
                        if (saved != null) {
                            remote = saved;
                            conversation(null);
                        }
                    });
        }
    }

    private String draftKey() {
        return session.isEmpty() ? "new/" + project : session;
    }

    private void rememberDraft() {
        if (session != null && input != null) {
            String draft = input.getText().toString();
            if (draft.isEmpty()) drafts.remove(draftKey());
            else drafts.put(draftKey(), draft);
        }
    }

    private void screen() {
        rememberDraft();
        if (root != null) getSystemService(InputMethodManager.class)
                .hideSoftInputFromWindow(root.getWindowToken(), 0);
        page++;
        ui.removeCallbacks(poll);
        ui.removeCallbacks(retry);
        pendingRead = null;
        reconnectDelay = 1000;
        unconfirmedWrite = false;
        session = null;
        decision = null;
        input = null;
        detail = null;
        action = null;
        loading = writing = false;
        root = layout(true);
        root.setBackgroundColor(paper);
        root.setFocusableInTouchMode(true);
        root.setOnApplyWindowInsetsListener((v, i) -> {
            v.setPadding(i.getSystemWindowInsetLeft(), i.getSystemWindowInsetTop(),
                    i.getSystemWindowInsetRight(), i.getSystemWindowInsetBottom());
            return i;
        });
        setContentView(root);
        root.requestFocus();
        scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setFillViewport(true);
        list = layout(true);
        list.setPadding(dp(14), dp(4), dp(14), dp(16));
        scroll.addView(list);
        status = centered("", 13, muted, false);
        status.setPadding(dp(16), dp(6), dp(16), dp(6));
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setVisibility(View.GONE);
    }

    private void content() {
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
    }

    private void feedback(String value, boolean failed) {
        status.setText(value);
        status.setTextColor(failed ? error : muted);
        status.setVisibility(value.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void pairing() {
        screen();
        project = null;
        drafts.clear();
        attachments.clear();
        LinearLayout bar = layout(false);
        bar.setPadding(dp(22), dp(4), dp(8), dp(4));
        flex(bar, text("轻喵", 19, ink, true));
        bar.addView(tool(R.drawable.ic_help, "连接帮助", () -> new AlertDialog.Builder(this)
                .setTitle("如何连接电脑？")
                .setMessage("打开电脑端轻喵，进入「设置 → 常规 → 手机遥控」，选择公网或局域网后开启配对。\n\n公网可使用手机流量，局域网需要手机和电脑连入同一网络。连接期间请保持电脑唤醒、联网并运行轻喵。\n\n配对码 3 分钟内有效，请勿分享。若已过期，请在电脑上重新开启配对。")
                .setPositiveButton("知道了", null).show()));
        add(root, bar, 0);
        content();
        boolean compact = getResources().getConfiguration().screenHeightDp < 660;
        boolean narrow = getResources().getConfiguration().screenWidthDp < 360
                || getResources().getConfiguration().fontScale > 1.12f;
        int side = dp(narrow ? 16 : 24);
        list.setPadding(side, dp(compact ? 4 : 16), side, dp(compact ? 8 : 20));
        list.setGravity(Gravity.CENTER_HORIZONTAL);
        list.addView(new Space(this), new LinearLayout.LayoutParams(-1, 0, 1));
        list.addView(icon(R.drawable.moon_cat, ink, compact ? 68 : 98));
        add(list, centered("连接你的电脑", compact ? 24 : 28, ink, true), compact ? 12 : 22);
        add(list, centered("用手机发任务，随时查看轻喵的进度", 15, muted, false), 8);
        LinearLayout steps = layout(true);
        steps.setPadding(dp(16), dp(16), dp(16), dp(16));
        steps.setBackground(box(soft, 20));
        step(steps, "1", "电脑端打开「设置 → 常规」");
        step(steps, "2", "在「手机遥控」中开启配对");
        add(list, steps, compact ? 16 : 32);
        list.addView(new Space(this), new LinearLayout.LayoutParams(-1, 0, 1.4f));
        add(list, status, 6);
        LinearLayout scan = layout(false);
        scan.setGravity(Gravity.CENTER);
        scan.setMinimumHeight(dp(56));
        scan.addView(icon(R.drawable.ic_scan, paper, 22));
        scan.addView(text("  扫描配对二维码", 16, paper, true));
        clickable(scan, ink, 30, this::scan);
        add(list, scan, 12);
        LinearLayout options = layout(false);
        flex(options, button("从相册识别", narrow ? 0 : R.drawable.ic_gallery, false, () -> {
            if (!writing) startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), 3);
        }));
        options.addView(new Space(this), dp(10), 1);
        flex(options, button("粘贴配对码", narrow ? 0 : R.drawable.ic_paste, false, this::paste));
        add(list, options, 12);
        add(list, centered("支持手机流量、Wi-Fi 或局域网直连", 13, muted, false), compact ? 8 : 18);
    }

    private void step(LinearLayout parent, String number, String label) {
        LinearLayout row = layout(false);
        TextView n = centered(number, 13, ink, true);
        n.setBackground(box(paper, 14));
        row.addView(n, dp(26), dp(26));
        TextView desc = text(label, 14, ink, false);
        desc.setPadding(dp(10), 0, 0, 0);
        flex(row, desc);
        add(parent, row, parent.getChildCount() == 0 ? 0 : 12);
    }

    private void scan() {
        if (writing) return;
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[] {Manifest.permission.CAMERA}, 1);
        else startActivityForResult(new Intent(this, ScanActivity.class), 2);
    }

    @Override
    public void onRequestPermissionsResult(int request, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(request, permissions, grants);
        if (request == 5) {
            if (grants.length > 0 && grants[0] == PackageManager.PERMISSION_GRANTED) startVoice();
            else feedback("未获麦克风权限，可在系统设置中允许后再试", true);
            return;
        }
        if (grants.length > 0 && grants[0] == PackageManager.PERMISSION_GRANTED) scan();
        else feedback("未获得相机权限，仍可粘贴配对码", true);
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == 4 && result == RESULT_OK && data != null && session != null) {
            String key = draftKey();
            ArrayList<ChatFile> current = new ArrayList<>(files());
            request(true, () -> ChatFile.select(getContentResolver(), data, current), selected -> {
                attachments.put(key, selected);
                renderFiles();
                feedback("", false);
                readSession();
            });
            updateAction();
        }
        if (request == 2 && result == RESULT_OK && data != null) pair(data.getStringExtra("code"));
        if (request == 3 && result == RESULT_OK && data != null && data.getData() != null) {
            feedback("正在识别配对二维码…", false);
            request(
                    true,
                    () -> ScanActivity.readImage(getContentResolver(), data.getData()),
                    this::pair);
        }
    }

    private void paste() {
        if (writing) return;
        EditText code = field("粘贴电脑端复制的完整配对码");
        code.setPadding(dp(24), dp(16), dp(24), dp(16));
        code.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        new AlertDialog.Builder(this)
                .setTitle("配对码")
                .setView(code)
                .setPositiveButton("连接", (d, i) -> pair(code.getText().toString()))
                .setNegativeButton("取消", null)
                .show();
    }

    private void pair(String code) {
        feedback("正在验证电脑…", false);
        request(
                true,
                () -> Remote.pair(getApplicationContext(), code),
                r -> {
                    remote = r;
                    conversation(null);
                });
    }

    private void disconnect() {
        new AlertDialog.Builder(this)
                .setTitle("断开与「" + remote.computer + "」的连接？")
                .setMessage("已提交的任务会在电脑上继续。再次连接需要重新配对。")
                .setPositiveButton(
                        "断开",
                        (d, i) -> {
                            Remote old = remote;
                            remote = null;
                            InternetRemote.forget(this);
                            pairing();
                            worker.submit(
                                    () -> {
                                        try {
                                            old.call("disconnect");
                                        } catch (Exception ignored) {
                                        }
                                    });
                        })
                .setNegativeButton("取消", null)
                .show();
    }

    private void chooseConversation(boolean projects) {
        if (writing || (picker != null && picker.isShowing())) return;
        picker = new ConversationPicker(this, remote, worker, project, projectName, session, projects,
                (nextProject, name, id) -> {
                    if (nextProject.equals(project) && id.equals(session) && !snapshot.isEmpty()) return;
                    rememberDraft();
                    session = null;
                    project = nextProject;
                    projectName = name;
                    conversation(id);
                });
        picker.setOnDismissListener(dialog -> { if (picker == dialog) picker = null; });
        picker.show();
    }

    private void computerMenu() {
        if (writing) return;
        String network = remote instanceof InternetRemote ? "公网" : "局域网";
        boolean fresh = "".equals(session);
        new AlertDialog.Builder(this)
                .setTitle(remote.computer + " · " + network)
                .setItems(new String[]{fresh ? "查看历史会话" : "刷新对话", "断开连接"}, (d, i) -> {
                    if (i == 1) disconnect();
                    else if (fresh) chooseConversation(false);
                    else if (session == null) conversation(null);
                    else {
                        version = "";
                        readSession();
                    }
                })
                .setNegativeButton("取消", null).show();
    }

    private void chatHeader() {
        LinearLayout bar = layout(false);
        bar.setPadding(dp(6), dp(4), dp(6), 0);
        bar.addView(tool(R.drawable.ic_folder, "切换项目", () -> chooseConversation(true)));
        LinearLayout profile = layout(true);
        profile.setGravity(Gravity.CENTER);
        boolean compact = getResources().getConfiguration().screenHeightDp < 550;
        ImageView avatar = icon(R.drawable.assistant_coral, ink, compact ? 30 : 44);
        avatar.clearColorFilter();
        profile.addView(avatar);
        TextView name = line("轻喵", 15, ink, true);
        Drawable chevron = getDrawable(R.drawable.ic_down).mutate();
        chevron.setBounds(0, 0, dp(13), dp(13));
        chevron.setTint(muted);
        name.setCompoundDrawablesRelative(null, null, chevron, null);
        name.setCompoundDrawablePadding(dp(3));
        name.setPadding(dp(10), dp(2), dp(6), dp(2));
        LinearLayout.LayoutParams chip = new LinearLayout.LayoutParams(-2, -2);
        chip.topMargin = dp(2);
        profile.addView(name, chip);
        profile.setContentDescription("轻喵，历史会话与新建会话");
        clickable(profile, paper, 20, () -> chooseConversation(false));
        flex(bar, profile);
        bar.addView(tool(R.drawable.ic_desktop, "电脑连接与刷新", this::computerMenu));
        add(root, bar, 0);
        detail = line("", 12, muted, false);
        detail.setGravity(Gravity.CENTER);
        detail.setPadding(dp(20), 0, dp(20), dp(4));
        add(root, detail, 2);
        add(root, status, 0);
        content();
    }

    private void openLast() {
        Remote host = remote;
        feedback("正在同步…", false);
        request(false, () -> host.call("projects"), result -> {
            host.mobileMedia = result.optBoolean("mobileMedia");
            JSONArray projects = result.getJSONArray("projects");
            if (projects.length() == 0) {
                feedback("请先在电脑上创建项目，再点右上角刷新", false);
                return;
            }
            JSONObject target = projects.getJSONObject(0);
            for (int i = 0; i < projects.length(); i++) {
                JSONObject item = projects.getJSONObject(i);
                if (item.getString("id").equals(host.lastProject)) {
                    target = item;
                    break;
                }
            }
            project = target.getString("id");
            projectName = target.getString("name");
            if (project.equals(host.lastProject) && host.lastSession != null) {
                conversation(host.lastSession);
                return;
            }
            String id = project;
            request(false, () -> host.call("sessions", "project", id, "cursor", ""), page -> {
                JSONArray items = page.getJSONArray("sessions");
                conversation(items.length() == 0 ? "" : items.getJSONObject(0).getString("id"));
            });
        });
    }

    // null is the initial lookup. An empty id is a local, unsent conversation.
    private void conversation(String id) {
        screen();
        session = id;
        run = snapshot = version = "";
        chatHeader();
        list.setPadding(dp(14), dp(4), dp(14), dp(12));
        fileStrip = new HorizontalScrollView(this);
        fileStrip.setHorizontalScrollBarEnabled(false);
        chips = layout(false);
        chips.setPadding(dp(14), 0, dp(8), 0);
        fileStrip.addView(chips);
        add(root, fileStrip, 0);
        LinearLayout compose = layout(false);
        compose.setBaselineAligned(false);
        GradientDrawable border = box(paper, 27);
        border.setStroke(dp(1), stroke);
        compose.setBackground(border);
        compose.setElevation(dp(2));
        compose.setPadding(dp(3), dp(2), dp(3), dp(2));
        attach = tool(R.drawable.ic_plus, "添加附件", this::pickFiles);
        compose.addView(attach);
        input = field("发送消息");
        input.setPadding(0, dp(10), 0, dp(10));
        input.setEnabled(id != null);
        input.setText(id == null ? "" : drafts.getOrDefault(draftKey(), ""));
        input.setSelection(input.length());
        input.setMaxLines(getResources().getConfiguration().screenHeightDp < 550 ? 2 : 4);
        flex(compose, input);
        microphone = tool(R.drawable.ic_mic, "语音", this::voiceMenu);
        microphone.setPadding(dp(14), dp(14), dp(14), dp(14));
        compose.addView(microphone);
        action = tool(R.drawable.ic_send, "发送", this::submit);
        compose.addView(action);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.setMargins(dp(14), dp(6), dp(14), dp(12));
        root.addView(compose, p);
        watch(input, this::updateAction);
        renderFiles();
        scroll.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (ob > ot && b - t < ob - ot && list.getHeight() - scroll.getScrollY() <= ob - ot + dp(64))
                scrollToEnd();
        });
        if (id == null) openLast();
        else if (id.isEmpty()) {
            detail.setText(projectName + " · 新会话");
            snapshot = "new";
            welcome();
            updateAction();
        } else {
            feedback("正在同步…", false);
            readSession();
        }
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration config) {
        super.onConfigurationChanged(config);
        if (input != null) input.setMaxLines(config.screenHeightDp < 550 ? 2 : 4);
    }

    private void scrollToEnd() {
        ScrollView target = scroll;
        LinearLayout messages = list;
        target.post(() -> target.scrollTo(0, messages.getHeight()));
    }

    private ArrayList<ChatFile> files() {
        return session == null ? new ArrayList<>() : attachments.getOrDefault(draftKey(), new ArrayList<>());
    }

    private void renderFiles() {
        chips.removeAllViews();
        fileStrip.setVisibility(files().isEmpty() ? View.GONE : View.VISIBLE);
        for (ChatFile file : files()) {
            LinearLayout chip = layout(false);
            chip.setBackground(box(soft, 16));
            chip.setPadding(dp(12), 0, 0, 0);
            TextView name = line(file.name, 14, ink, false);
            name.setMaxWidth(dp(200));
            chip.addView(name);
            ImageButton remove = tool(R.drawable.ic_close, "移除" + file.name, () -> {
                if (writing) return;
                files().remove(file);
                renderFiles();
            });
            remove.setBackground(null);
            remove.setPadding(dp(16), dp(16), dp(16), dp(16));
            chip.addView(remove);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
            p.rightMargin = dp(8);
            chips.addView(chip, p);
        }
        updateAction();
    }

    private boolean mediaAvailable() {
        if (writing || session == null) return false;
        if (remote.mobileMedia) return true;
        feedback("请更新电脑端轻喵以使用语音和附件，仍可发送文字", true);
        return false;
    }

    private void pickFiles() {
        if (!mediaAvailable()) return;
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), 4);
    }

    private void voiceMenu() {
        if (!mediaAvailable()) return;
        new AlertDialog.Builder(this).setTitle("语音")
                .setItems(new String[]{"语音聊天", "语音输入"}, (dialog, index) -> {
                    dictate = index == 1;
                    if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
                        startVoice();
                    else requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 5);
                }).setNegativeButton("取消", null).show();
    }

    private void startVoice() {
        if (!mediaAvailable() || voice != null) return;
        ui.removeCallbacks(poll);
        ui.removeCallbacks(retry);
        voice = new VoiceChat(this, remote, worker, dictate, text -> {
            if (input.length() > 0) input.append(" ");
            input.append(text);
            input.requestFocus();
        });
        voice.setOnDismissListener(dialog -> {
            voice = null;
            if (active && !isDestroyed()) readSession();
        });
        voice.show();
    }

    private void updateAction() {
        if (upload != null && !writing) upload = null;
        boolean transferring = upload != null && upload.get();
        boolean busy = !run.isEmpty();
        attach.setEnabled(!writing && session != null);
        microphone.setEnabled(!writing && session != null);
        boolean enabled = !writing && !snapshot.isEmpty()
                && (busy || !input.getText().toString().trim().isEmpty() || !files().isEmpty());
        enabled |= transferring;
        action.setEnabled(enabled);
        action.setImageResource(busy || transferring ? R.drawable.ic_stop : R.drawable.ic_send);
        action.setContentDescription(transferring ? "取消上传" : busy ? "停止任务" : "发送");
        action.setColorFilter(android.graphics.Color.WHITE);
        action.setBackground(new InsetDrawable(box(getColor(R.color.chat_accent), 20), dp(5)));
        action.setAlpha(enabled ? 1f : 0.48f);
    }

    private void welcome() {
        bubble(false, "我是轻喵，今天想聊点什么？", null);
    }

    private void submit() {
        if (upload != null && upload.compareAndSet(true, false)) {
            action.setEnabled(false);
            feedback("正在取消上传…", false);
            return;
        }
        if (writing) return;
        String text = input.getText().toString().trim(), current = run, id = session;
        if (current.isEmpty() && !files().isEmpty() && !mediaAvailable()) return;
        if (text.isEmpty() && !files().isEmpty()) text = "请查看附件。";
        final String prompt = text;
        if (!current.isEmpty()) {
            new AlertDialog.Builder(this)
                    .setTitle("停止当前任务？")
                    .setMessage("电脑上已完成的操作会保留。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton(
                            "停止任务",
                            (d, i) -> {
                                if (current.equals(run)) mutate("stop", current, id);
                            })
                    .show();
        } else if (!text.isEmpty() && id.isEmpty()) {
            String target = project;
            input.setEnabled(false);
            action.setEnabled(false);
            feedback("正在新建会话…", false);
            request(true, () -> remote.call("create", "project", target), r -> {
                String created = r.getString("id");
                String key = draftKey();
                drafts.remove(key);
                if (attachments.containsKey(key)) attachments.put(created, attachments.remove(key));
                session = created;
                mutate("send", prompt, created);
            });
        } else if (!text.isEmpty()) mutate("send", text, id);
        else input.setError("请先输入任务");
    }

    private void mutate(String kind, String payload, String id) {
        if (writing) return;
        boolean send = kind.equals("send");
        Remote host = remote;
        ArrayList<ChatFile> selected = new ArrayList<>(files());
        AtomicBoolean transferring = send && !selected.isEmpty() ? new AtomicBoolean(true) : null;
        upload = transferring;
        int epoch = page;
        feedback(send ? "正在发送…" : "正在停止…", false);
        input.setEnabled(false);
        action.setEnabled(false);
        request(
                true,
                () -> {
                    if (!send) return host.call("stop", "run", payload);
                    if (selected.isEmpty()) return host.call("send", "session", id, "prompt", payload);
                    String token = ChatFile.upload(getContentResolver(), host, id, selected, transferring,
                            label -> ui.post(() -> {
                                if (page == epoch && writing && transferring.get()) feedback(label, false);
                            }));
                    if (!transferring.compareAndSet(true, false))
                        throw new Remote.Failure("已取消上传，附件保留在草稿中");
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                    ui.post(() -> {
                        if (page != epoch || isDestroyed()) return;
                        updateAction();
                        feedback("正在发送…", false);
                    });
                    return host.call("send", "session", id, "prompt", payload, "upload", token);
                },
                r -> {
                    if (send) {
                        input.setText("");
                        attachments.remove(draftKey());
                        renderFiles();
                    }
                    snapshot = version = "";
                    updateAction();
                    readSession();
                });
        updateAction();
    }

    // Skip generic fallback labels, keeping the original model indices intact.
    private static final Pattern OTHER = Pattern.compile(
            "^(?:其他|其它|other)\\s*(?:[（(](?:请说明|请填写|自定义|请补充|请指定|please specify)[)）])?[:：…]*$",
            Pattern.CASE_INSENSITIVE);

    private final class DecisionCard extends LinearLayout {
        final String runId, choiceId;
        final RadioGroup choices = new RadioGroup(MainActivity.this);
        final EditText custom = field("输入你的想法或具体要求…");
        final TextView confirm = button("确认并继续", 0, true, this::answer);
        int selected = -1;

        DecisionCard(JSONObject item) throws JSONException {
            super(MainActivity.this);
            runId = run;
            choiceId = item.getString("id");
            setOrientation(VERTICAL);
            setBackground(box(soft, 20));
            setPadding(dp(16), dp(16), dp(16), dp(16));
            add(this, text("等待你选择", 13, positive, true), 0);
            add(this, text(item.getString("question"), 17, ink, true), 6);
            JSONArray options = item.getJSONArray("options");
            for (int i = 0; i < options.length(); i++) {
                String label = options.getString(i);
                if (!OTHER.matcher(label.trim()).matches()) option(label, i);
            }
            option("其他", -2);
            add(this, choices, 8);
            custom.setFilters(new InputFilter[]{new InputFilter.LengthFilter(4000)});
            custom.setBackground(box(paper, 12));
            custom.setVisibility(GONE);
            add(this, custom, 4);
            add(this, text("仅用于本次选择，不更改权限。", 12, muted, false), 10);
            add(this, confirm, 12);
            choices.setOnCheckedChangeListener((group, checked) -> {
                RadioButton choice = group.findViewById(checked);
                selected = choice == null ? -1 : (int) choice.getTag();
                custom.setVisibility(selected == -2 ? VISIBLE : GONE);
                if (selected == -2) custom.requestFocus();
                update();
            });
            watch(custom, this::update);
            update();
        }

        private void option(String label, int index) {
            RadioButton row = new RadioButton(MainActivity.this);
            row.setId(View.generateViewId());
            row.setTag(index);
            row.setText(label);
            row.setTextSize(15);
            row.setTextColor(ink);
            row.setButtonTintList(android.content.res.ColorStateList.valueOf(positive));
            row.setMinHeight(dp(48));
            row.setPadding(dp(6), dp(8), 0, dp(8));
            choices.addView(row, new RadioGroup.LayoutParams(-1, -2));
        }

        void update() {
            boolean ready = selected >= 0 || (selected == -2 && !custom.getText().toString().trim().isEmpty());
            confirm.setEnabled(!writing && ready);
            confirm.setAlpha(confirm.isEnabled() ? 1f : 0.45f);
            custom.setEnabled(!writing);
            for (int i = 0; i < choices.getChildCount(); i++)
                choices.getChildAt(i).setEnabled(!writing);
        }

        private void answer() {
            if (writing || decision != this || !runId.equals(run) || !confirm.isEnabled()) return;
            String id = session;
            String key = selected == -2 ? "customText" : "index";
            String value = selected == -2 ? custom.getText().toString().trim() : Integer.toString(selected);
            feedback("正在提交回答…", false);
            ui.removeCallbacks(poll);
            request(true, () -> remote.call("decision", "session", id, "run", runId,
                            "id", choiceId, key, value),
                    r -> {
                        list.removeView(this);
                        decision = null;
                        detail.setText("已回答，等待电脑继续…");
                        feedback("", false);
                        version = snapshot = "";
                        readSession();
                    });
            update();
            updateAction();
        }
    }

    private void readSession() {
        if (loading || writing || session == null || session.isEmpty() || voice != null) return;
        ui.removeCallbacks(poll);
        String id = session;
        String known = version;
        request(
                false,
                () -> remote.call("view", "session", id, "version", known, "decisions", "1", "files", "1"),
                r -> {
                    if (r.optBoolean("unchanged")) {
                        if (active) ui.postDelayed(poll, run.isEmpty() ? 8000 : 1800);
                        return;
                    }
                    version = r.optString("version");
                    remote.mobileMedia = r.optBoolean("mobileMedia", remote.mobileMedia);
                    if (!id.equals(remote.lastSession) || !project.equals(remote.lastProject))
                        remote.remember(getApplicationContext(), project, id, worker);
                    run = r.optString("run");
                    String state = r.optString("status");
                    String label = projectName + " · " + r.optString("title", "新会话");
                    if (state.equals("failed")) label = "执行失败 · " + label;
                    else if (state.equals("interrupted")) label = "任务中断 · " + label;
                    else if (state.equals("cancelled")) label = "已停止 · " + label;
                    JSONObject item = run.isEmpty() ? null : r.optJSONObject("decision");
                    if (item != null) label = "等待你选择";
                    else if (!run.isEmpty()) label = "执行中  ·  工具调用 " + r.optInt("tools") + " 次";
                    feedback(!run.isEmpty() && !r.has("decision")
                            ? "此电脑端暂不支持同步提问，如有等待请在电脑上查看。" : "", false);
                    detail.setText(label);
                    detail.setTextColor(state.equals("failed") ? error : run.isEmpty() ? muted : positive);
                    input.setEnabled(true);
                    input.setHint(item != null ? "请在问题卡片中回答" :
                            run.isEmpty() ? "发送消息" : "可先写下下一条任务");
                    String next = r.toString();
                    if (!next.equals(snapshot)) {
                        boolean bottom =
                                list.getHeight() - scroll.getScrollY() - scroll.getHeight() < dp(96)
                                        || snapshot.isEmpty();
                        if (item == null) decision = null;
                        else if (decision == null || !decision.runId.equals(run)
                                || !decision.choiceId.equals(item.getString("id"))) {
                            decision = new DecisionCard(item);
                            bottom = true;
                        }
                        list.removeAllViews();
                        JSONArray messages = r.getJSONArray("messages");
                        if (r.optBoolean("older"))
                            add(list, text("仅显示最近 50 条消息", 13, muted, false), 10);
                        if (messages.length() == 0 && run.isEmpty()) {
                            welcome();
                        } else list.setGravity(Gravity.TOP);
                        for (int i = 0; i < messages.length(); i++) {
                            JSONObject m = messages.getJSONObject(i);
                            bubble(m.optString("role").equals("user"), m.optString("text"), m);
                        }
                        if (!run.isEmpty() && (item == null || !r.optString("progress").isEmpty()))
                            bubble(
                                    false,
                                    r.optString("progress").isEmpty()
                                            ? "轻喵正在处理…"
                                            : r.optString("progress"), null);
                        if (decision != null) add(list, decision, 18);
                        if (!r.optString("failure").isEmpty())
                            add(list, text(r.optString("failure"), 15, error, false), 12);
                        snapshot = next;
                        if (bottom) scrollToEnd();
                    }
                    updateAction();
                    if (active) ui.postDelayed(poll, run.isEmpty() ? 8000 : 1800);
                });
    }

    private void bubble(boolean mine, String value, JSONObject message) {
        if (mine) {
            TextView v = text(value, 16, ink, false);
            v.setLineSpacing(dp(4), 1);
            v.setTextIsSelectable(true);
            v.setPadding(dp(16), dp(11), dp(16), dp(11));
            v.setBackground(box(getColor(R.color.chat_user), 20));
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
            p.gravity = Gravity.END;
            p.setMargins(dp(36), dp(16), 0, 0);
            list.addView(v, p);
            if (message.optInt("attachments") > 0) {
                TextView count = text(message.optInt("attachments") + " 个附件", 13, muted, false);
                count.setGravity(Gravity.END);
                add(list, count, 4);
            }
            return;
        }
        LinearLayout reply = layout(true);
        reply.setBackground(box(soft, 20));
        reply.setPadding(dp(15), dp(11), dp(15), dp(11));
        LinearLayout.LayoutParams bubble = new LinearLayout.LayoutParams(-2, -2);
        bubble.setMargins(0, dp(14), dp(20), 0);
        if (!value.isEmpty()) list.addView(reply, bubble);
        JSONArray entries = message == null ? null : message.optJSONArray("files");
        java.util.ArrayList<String> files = new java.util.ArrayList<>();
        if (entries != null) {
            for (int i = 0; i < entries.length(); i++) files.add(entries.optString(i));
        }
        java.util.function.Consumer<String> open = path -> {
            if (preview != null && preview.isShowing()) return;
            preview = new FilePreview(this, path, () -> preview = null);
            preview.load(worker, remote, session, message.optString("id"), path);
        };
        new MessageText(this, files, open).render(reply, value);
        if (!files.isEmpty()) {
            TextView show = button("预览文件  ·  " + files.size(), R.drawable.ic_folder, false, () -> {
                String[] names = files.stream().sorted().toArray(String[]::new);
                String[] labels = new String[names.length];
                for (int i = 0; i < names.length; i++) {
                    String name = names[i].substring(names[i].lastIndexOf('/') + 1);
                    long matches = files.stream().filter(f -> f.equals(name) || f.endsWith("/" + name)).count();
                    labels[i] = matches == 1 ? name : names[i];
                }
                new AlertDialog.Builder(this).setTitle("会话文件")
                        .setItems(labels, (d, i) -> open.accept(names[i]))
                        .setNegativeButton("取消", null).show();
            });
            LinearLayout.LayoutParams file = new LinearLayout.LayoutParams(-2, -2);
            file.topMargin = dp(8);
            list.addView(show, file);
        }
        if (message != null && !value.isEmpty()) {
            ImageButton copy = tool(R.drawable.ic_copy, "复制回复", () -> {
                getSystemService(ClipboardManager.class).setPrimaryClip(
                        ClipData.newPlainText("轻喵", value));
                if (Build.VERSION.SDK_INT < 33)
                    Toast.makeText(this, "已复制", Toast.LENGTH_SHORT).show();
            });
            copy.setColorFilter(muted);
            copy.setPadding(dp(14), dp(14), dp(14), dp(14));
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(dp(48), dp(48));
            cp.leftMargin = -dp(14);
            list.addView(copy, cp);
        }
    }

    private interface Success<T> {
        void accept(T result) throws Exception;
    }

    private <T> void request(boolean write, Callable<T> job, Success<T> success) {
        int epoch = page;
        ui.removeCallbacks(retry);
        pendingRead = null;
        if (write) {
            writing = true;
            unconfirmedWrite = false;
        } else loading = true;
        worker.submit(
                () -> {
                    try {
                        T result = job.call();
                        ui.post(
                                () -> {
                                    if (epoch != page || isDestroyed()) return;
                                    if (write) writing = false;
                                    else {
                                        loading = false;
                                        if (writing) return;
                                    }
                                    reconnectDelay = 1000;
                                    try {
                                        success.accept(result);
                                        if (!write && unconfirmedWrite) {
                                            unconfirmedWrite = false;
                                            Toast.makeText(MainActivity.this,
                                                    "已刷新，请核对上次操作结果，避免重复提交",
                                                    Toast.LENGTH_LONG).show();
                                        }
                                    } catch (Exception e) {
                                        feedback("数据格式异常，请更新电脑端", true);
                                    }
                                });
                    } catch (Exception e) {
                        ui.post(
                                () -> {
                                    if (epoch != page || isDestroyed()) return;
                                    if (write) writing = false;
                                    else {
                                        loading = false;
                                        if (writing) return;
                                    }
                                    if (session != null) {
                                        input.setEnabled(true);
                                        updateAction();
                                        if (decision != null) decision.update();
                                    }
                                    String msg;
                                    if (e instanceof Remote.Failure) msg = e.getMessage();
                                    else if (e instanceof SSLHandshakeException
                                            || e instanceof SSLPeerUnverifiedException)
                                        msg = "无法验证连接，请检查系统时间和网络";
                                    else if (e instanceof java.io.IOException
                                            && remote instanceof InternetRemote
                                            && !(e instanceof java.net.ProtocolException)) {
                                        // Never replay a mutation. Reconcile its result with a fresh read.
                                        if (write) {
                                            unconfirmedWrite = true;
                                            if (session != null && !session.isEmpty())
                                                scheduleRetry(e, this::readSession);
                                            msg = pendingRead == null ? "未收到新建确认，请在历史会话中核对"
                                                    : "未收到确认，正在刷新结果，请勿重复提交";
                                        } else {
                                            // Retry startup reads as-is, otherwise fetch a fresh chat.
                                            msg = scheduleRetry(e, session == null
                                                    ? () -> request(false, job, success) : this::readSession);
                                        }
                                    } else if (write && remote != null) msg = "未收到确认，请刷新查看结果，避免重复提交";
                                    else msg = "连接失败，请检查网络和电脑配对状态";
                                    if (session != null) {
                                        version = "";
                                        if (write && active && decision != null && pendingRead == null) {
                                            ui.removeCallbacks(poll);
                                            ui.postDelayed(poll, 1500);
                                        }
                                    }
                                    feedback(msg, true);
                                });
                    }
                });
    }

    @Override
    public void onBackPressed() {
        if (writing) {
            feedback("正在处理，请稍候…", false);
            return;
        }
        if (remote == null || !moveTaskToBack(true)) super.onBackPressed();
    }

    @Override
    protected void onResume() {
        super.onResume();
        active = true;
        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network network) {
                if (networkCallback == this) retryRead();
            }
        };
        getSystemService(ConnectivityManager.class).registerDefaultNetworkCallback(networkCallback, ui);
        if (pendingRead != null) retryRead();
        else if (session != null) readSession();
    }

    @Override
    protected void onPause() {
        active = false;
        if (voice != null) voice.dismiss();
        if (preview != null && preview.isShowing()) preview.pauseMedia();
        getSystemService(ConnectivityManager.class).unregisterNetworkCallback(networkCallback);
        networkCallback = null;
        ui.removeCallbacks(retry);
        ui.removeCallbacks(poll);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (picker != null) picker.dismiss();
        if (voice != null) voice.dismiss();
        if (preview != null) preview.dismiss();
        worker.shutdownNow();
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
