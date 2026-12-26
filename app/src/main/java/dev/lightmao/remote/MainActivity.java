package dev.lightmao.remote;

import android.Manifest;
import android.app.*;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.graphics.drawable.*;
import android.os.*;
import android.text.*;
import android.view.*;
import android.widget.*;

import org.json.*;

import java.util.concurrent.*;

import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLPeerUnverifiedException;

public class MainActivity extends Activity {
    private static final int BG = 0xfff7f7fc,
            PAPER = 0xffffffff,
            INK = 0xff25233d,
            MUTED = 0xff666780,
            PURPLE = 0xff6350ce,
            LILAC = 0xffece9ff,
            RED = 0xffb8354b;
    // Only InternetRemote persists a session, encrypted with Android Keystore.
    private static Remote remote;
    private String version = "";
    private int reconnectDelay = 2000;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private int page;
    private boolean active, loading, writing;
    private String project, projectName, session, run = "", snapshot = "";
    private LinearLayout root, list;
    private ScrollView scroll;
    private TextView status, title, action;
    private EditText input;
    private final Runnable poll =
            () -> {
                if (active && session != null) readSession();
            };

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        if (remote != null) projects();
        else {
            pairing();
            request(
                    true,
                    () -> InternetRemote.restore(getApplicationContext()),
                    saved -> {
                        if (saved != null) {
                            remote = saved;
                            projects();
                        }
                    });
        }
    }

    private int dp(float n) {
        return Math.round(n * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable box(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radius));
        return d;
    }

    private LinearLayout layout(boolean vertical) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(vertical ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        if (!vertical) l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    private void add(LinearLayout parent, View v, int gap) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = dp(gap);
        parent.addView(v, p);
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView v = new TextView(this);
        v.setText(value);
        v.setTextSize(size);
        v.setTextColor(color);
        if (bold) v.setTypeface(Typeface.DEFAULT_BOLD);
        v.setLineSpacing(dp(2), 1);
        return v;
    }

    private TextView button(String label, boolean primary, Runnable tap) {
        TextView v = text(label, 16, primary ? PAPER : PURPLE, true);
        v.setGravity(Gravity.CENTER);
        v.setPadding(dp(14), dp(12), dp(14), dp(12));
        v.setMinHeight(dp(48));
        v.setBackground(
                new RippleDrawable(
                        android.content.res.ColorStateList.valueOf(0x226350ce),
                        box(primary ? PURPLE : LILAC, 16),
                        null));
        v.setOnClickListener(e -> tap.run());
        v.setFocusable(true);
        return v;
    }

    private ImageView mao(int size) {
        ImageView img = new ImageView(this);
        img.setImageResource(R.drawable.moon_cat);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(dp(size), dp(size));
        p.gravity = Gravity.CENTER;
        img.setLayoutParams(p);
        return img;
    }

    private EditText field(String hint) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setTextSize(16);
        e.setTextColor(INK);
        e.setHintTextColor(MUTED);
        e.setBackground(box(PAPER, 16));
        e.setPadding(dp(15), dp(14), dp(15), dp(14));
        e.setMaxLines(5);
        e.setFilters(new InputFilter[] {new InputFilter.LengthFilter(16000)});
        e.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        return e;
    }

    private void screen() {
        page++;
        ui.removeCallbacks(poll);
        session = null;
        loading = writing = false;
        root = layout(true);
        root.setBackgroundColor(BG);
        root.setPadding(dp(20), dp(12), dp(20), dp(14));
        root.setOnApplyWindowInsetsListener(
                (v, i) -> {
                    v.setPadding(
                            dp(20) + i.getSystemWindowInsetLeft(),
                            dp(12) + i.getSystemWindowInsetTop(),
                            dp(20) + i.getSystemWindowInsetRight(),
                            dp(14) + i.getSystemWindowInsetBottom());
                    return i;
                });
        setContentView(root);
        scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setFillViewport(true);
        list = layout(true);
        list.setPadding(0, 0, 0, dp(16));
        scroll.addView(list);
        status = text("", 14, MUTED, false);
    }

    private void content() {
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
    }

    private void feedback(String value, boolean error) {
        status.setText(value);
        status.setTextColor(error ? RED : MUTED);
    }

    private void pairing() {
        screen();
        project = null;
        content();
        list.setGravity(Gravity.CENTER);
        list.addView(mao(114));
        TextView heading = text("轻喵", 32, INK, true);
        heading.setGravity(Gravity.CENTER);
        add(list, heading, 10);
        TextView subtitle = text("让电脑上的 Agent 接着工作", 16, MUTED, false);
        subtitle.setGravity(Gravity.CENTER);
        add(list, subtitle, 6);
        LinearLayout steps = layout(true);
        steps.setBackground(box(PAPER, 22));
        steps.setPadding(dp(20), dp(20), dp(20), dp(20));
        add(steps, text("连接你的电脑", 18, INK, true), 0);
        add(steps, text("1    电脑打开轻喵「设置 → 常规」", 15, MUTED, false), 14);
        add(steps, text("2    手机遥控选择「公网」并开启配对", 15, MUTED, false), 10);
        add(steps, text("3    出门前扫码，保持电脑唤醒并联网", 15, MUTED, false), 10);
        add(list, steps, 34);
        add(list, button("扫描配对二维码", true, this::scan), 22);
        LinearLayout alternatives = layout(false);
        alternatives.addView(
                button(
                        "从相册识别",
                        false,
                        () -> {
                            if (!writing)
                                startActivityForResult(
                                        new Intent(Intent.ACTION_OPEN_DOCUMENT)
                                                .addCategory(Intent.CATEGORY_OPENABLE)
                                                .setType("image/*"),
                                        3);
                        }),
                new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout.LayoutParams pasteParams = new LinearLayout.LayoutParams(0, -2, 1);
        pasteParams.leftMargin = dp(10);
        alternatives.addView(button("粘贴配对码", false, this::paste), pasteParams);
        add(list, alternatives, 10);
        status.setGravity(Gravity.CENTER);
        add(list, status, 16);
        feedback("公网支持手机流量，也可在同一局域网直连", false);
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
        if (grants.length > 0 && grants[0] == PackageManager.PERMISSION_GRANTED) scan();
        else feedback("未获得相机权限，仍可粘贴配对码", true);
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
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
                    projects();
                });
    }

    private void header(String name, Runnable refresh) {
        LinearLayout bar = layout(false);
        if (project == null) bar.addView(mao(44));
        else bar.addView(button("返回", false, this::onBackPressed));
        title = text(name, 20, INK, true);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setPadding(dp(12), 0, dp(8), 0);
        bar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        bar.addView(
                button(
                        project == null ? "断开" : "刷新",
                        false,
                        () -> {
                            if (writing) return;
                            if (project == null) disconnect();
                            else refresh.run();
                        }));
        add(root, bar, 0);
        add(root, status, 14);
        status.setPadding(0, 0, 0, dp(10));
        content();
    }

    private void disconnect() {
        new AlertDialog.Builder(this)
                .setTitle("断开与电脑的连接？")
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

    private void card(String name, String sub, Runnable tap) {
        LinearLayout row = layout(false);
        row.setBackground(box(PAPER, 18));
        row.setPadding(dp(18), dp(18), dp(18), dp(18));
        LinearLayout body = layout(true);
        TextView label = text(name, 17, INK, true);
        label.setMaxLines(2);
        add(body, label, 0);
        TextView caption = text(sub, 14, MUTED, false);
        caption.setMaxLines(2);
        caption.setEllipsize(TextUtils.TruncateAt.END);
        add(body, caption, 5);
        row.addView(body, new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(text("  ›", 26, PURPLE, false));
        row.setOnClickListener(
                v -> {
                    if (!writing) tap.run();
                });
        add(list, row, 12);
    }

    private void projects() {
        screen();
        project = null;
        header("我的电脑", this::projects);
        feedback("正在读取项目…", false);
        add(list, text("选择项目", 25, INK, true), 16);
        add(root, button("刷新项目", false, this::projects), 8);
        request(
                false,
                () -> remote.call("projects"),
                r -> {
                    feedback(connection(), false);
                    JSONArray items = r.getJSONArray("projects");
                    if (items.length() == 0) add(list, text("请先在电脑上创建项目", 16, MUTED, false), 20);
                    for (int i = 0; i < items.length(); i++) {
                        JSONObject item = items.getJSONObject(i);
                        card(
                                item.getString("name"),
                                "查看会话或新建任务",
                                () -> {
                                    project = item.optString("id");
                                    projectName = item.optString("name");
                                    sessions();
                                });
                    }
                });
    }

    private String connection() {
        return (remote instanceof InternetRemote ? "公网已连接  ·  " : "局域网已连接  ·  ") + remote.computer;
    }

    private void sessions() {
        screen();
        header(projectName, this::sessions);
        add(list, text("会话", 25, INK, true), 12);
        add(
                root,
                button(
                        "＋  新建会话",
                        true,
                        () -> {
                            if (writing) return;
                            String id = project;
                            request(
                                    true,
                                    () -> remote.call("create", "project", id),
                                    r -> conversation(r.getString("id")));
                        }),
                8);
        loadPage("");
    }

    private void loadPage(String cursor) {
        String id = project;
        feedback("正在读取会话…", false);
        request(
                false,
                () -> remote.call("sessions", "project", id, "cursor", cursor),
                r -> {
                    feedback(connection(), false);
                    JSONArray items = r.getJSONArray("sessions");
                    if (!cursor.isEmpty()) list.removeViewAt(list.getChildCount() - 1);
                    if (items.length() == 0 && cursor.isEmpty())
                        add(list, text("还没有会话，新建一个开始吧", 16, MUTED, false), 20);
                    for (int i = 0; i < items.length(); i++) {
                        JSONObject item = items.getJSONObject(i);
                        String sub = item.optString("preview").replaceFirst("^#{1,6} +", "");
                        card(
                                item.getString("title"),
                                "running".equals(item.optString("status"))
                                        ? "执行中"
                                        : sub.isEmpty() ? "暂无消息" : sub,
                                () -> conversation(item.optString("id")));
                    }
                    String next = r.optString("cursor");
                    if (!next.isEmpty())
                        add(
                                list,
                                button(
                                        "加载更多",
                                        false,
                                        () -> {
                                            if (!loading) loadPage(next);
                                        }),
                                12);
                });
    }

    private void conversation(String id) {
        screen();
        session = id;
        run = snapshot = version = "";
        reconnectDelay = 2000;
        header("会话", this::readSession);
        feedback("正在同步…", false);
        LinearLayout compose = layout(false);
        input = field("给电脑上的轻喵发任务");
        compose.addView(input, new LinearLayout.LayoutParams(0, -2, 1));
        action = button("发送", true, this::submit);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
        p.leftMargin = dp(8);
        compose.addView(action, p);
        add(root, compose, 8);
        action.setEnabled(false);
        readSession();
    }

    private void submit() {
        if (writing) return;
        String text = input.getText().toString().trim(), current = run, id = session;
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
        } else if (!text.isEmpty()) mutate("send", text, id);
        else input.setError("请先输入任务");
    }

    private void mutate(String kind, String payload, String id) {
        if (writing) return;
        boolean send = kind.equals("send");
        feedback(send ? "正在发送…" : "正在停止…", false);
        input.setEnabled(false);
        action.setEnabled(false);
        request(
                true,
                () ->
                        send
                                ? remote.call("send", "session", id, "prompt", payload)
                                : remote.call("stop", "run", payload),
                r -> {
                    if (send) input.setText("");
                    snapshot = version = "";
                    readSession();
                });
    }

    private void readSession() {
        if (loading || writing || session == null) return;
        ui.removeCallbacks(poll);
        String id = session;
        String known = version;
        request(
                false,
                () -> remote.call("view", "session", id, "version", known),
                r -> {
                    reconnectDelay = 2000;
                    if (r.optBoolean("unchanged")) {
                        if (active) ui.postDelayed(poll, run.isEmpty() ? 8000 : 1800);
                        return;
                    }
                    version = r.optString("version");
                    title.setText(r.optString("title"));
                    run = r.optString("run");
                    String state = r.optString("status");
                    String label =
                            switch (state) {
                                case "completed" -> "已完成";
                                case "cancelled" -> "已停止";
                                case "failed" -> "执行失败";
                                case "interrupted" -> "任务中断";
                                default -> "等待任务";
                            };
                    if (!run.isEmpty()) label = "执行中  ·  工具调用 " + r.optInt("tools") + " 次";
                    feedback(projectName + "  /  " + label, state.equals("failed"));
                    input.setEnabled(true);
                    action.setEnabled(true);
                    action.setText(run.isEmpty() ? "发送" : "停止");
                    action.setBackground(box(run.isEmpty() ? PURPLE : RED, 16));
                    String next = r.toString();
                    if (!next.equals(snapshot)) {
                        boolean bottom =
                                list.getHeight() - scroll.getScrollY() - scroll.getHeight() < dp(96)
                                        || snapshot.isEmpty();
                        list.removeAllViews();
                        JSONArray messages = r.getJSONArray("messages");
                        if (r.optBoolean("older"))
                            add(list, text("仅显示最近 50 条消息", 13, MUTED, false), 10);
                        if (messages.length() == 0 && run.isEmpty()) {
                            list.setGravity(Gravity.CENTER);
                            list.addView(mao(90));
                            TextView empty = text("想让电脑帮你做点什么？", 18, INK, true);
                            empty.setGravity(Gravity.CENTER);
                            add(list, empty, 16);
                        } else list.setGravity(Gravity.TOP);
                        for (int i = 0; i < messages.length(); i++) {
                            JSONObject m = messages.getJSONObject(i);
                            bubble(m.optString("role").equals("user"), m.optString("text"));
                        }
                        if (!run.isEmpty())
                            bubble(
                                    false,
                                    r.optString("progress").isEmpty()
                                            ? "轻喵正在处理…"
                                            : r.optString("progress"));
                        if (!r.optString("failure").isEmpty())
                            add(list, text(r.optString("failure"), 15, RED, false), 12);
                        snapshot = next;
                        if (bottom) scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
                    }
                    if (active) ui.postDelayed(poll, run.isEmpty() ? 8000 : 1800);
                });
    }

    private void bubble(boolean mine, String value) {
        TextView v = text(value, 16, INK, false);
        if (!mine) v.setText(MessageText.format(value));
        v.setPadding(dp(16), dp(13), dp(16), dp(13));
        v.setBackground(box(mine ? LILAC : PAPER, 18));
        v.setTextIsSelectable(true);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
        p.gravity = mine ? Gravity.END : Gravity.START;
        p.setMargins(mine ? dp(34) : 0, dp(12), mine ? 0 : dp(20), 0);
        list.addView(v, p);
    }

    private interface Success<T> {
        void accept(T result) throws Exception;
    }

    private <T> void request(boolean write, Callable<T> job, Success<T> success) {
        int epoch = page;
        if (write) writing = true;
        else loading = true;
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
                                    try {
                                        success.accept(result);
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
                                        action.setEnabled(!snapshot.isEmpty());
                                    }
                                    String msg;
                                    if (e instanceof Remote.Failure) msg = e.getMessage();
                                    else if (e instanceof SSLHandshakeException
                                            || e instanceof SSLPeerUnverifiedException)
                                        msg = "无法验证连接，请检查系统时间和网络";
                                    else if (write && remote != null) msg = "未收到确认，请刷新查看结果，避免重复提交";
                                    else msg = "连接失败，请检查网络和电脑配对状态";
                                    // Only read operations may be automatically retried.
                                    if (!write
                                            && session == null
                                            && remote instanceof InternetRemote
                                            && !(e instanceof Remote.Failure)) {
                                        msg = "网络中断，正在重连电脑…";
                                        ui.postDelayed(
                                                () -> {
                                                    if (epoch == page
                                                            && active
                                                            && !writing
                                                            && !loading) {
                                                        if (project == null) projects();
                                                        else sessions();
                                                    }
                                                },
                                                5000);
                                    }
                                    if (session != null) {
                                        version = "";
                                        if (!write && active && remote instanceof InternetRemote) {
                                            ui.removeCallbacks(poll);
                                            ui.postDelayed(poll, reconnectDelay);
                                            reconnectDelay = Math.min(15000, reconnectDelay * 2);
                                            if (!(e instanceof Remote.Failure))
                                                msg = "网络中断，正在重连电脑…";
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
        if (session != null) sessions();
        else if (project != null) projects();
        else super.onBackPressed();
    }

    @Override
    protected void onResume() {
        super.onResume();
        active = true;
        if (session != null) readSession();
    }

    @Override
    protected void onPause() {
        active = false;
        ui.removeCallbacks(poll);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        worker.shutdownNow();
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
