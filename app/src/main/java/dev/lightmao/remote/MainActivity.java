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

import java.util.HashMap;
import java.util.Locale;
import java.util.concurrent.*;
import java.util.regex.Pattern;

import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLPeerUnverifiedException;

public class MainActivity extends MaoActivity {
    private TextView detail, noResults;
    private ImageButton action;
    private EditText search;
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
    private TextView status, title;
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
        return w;
    }

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        if (getLastNonConfigurationInstance() instanceof Workspace w && w.host == remote) {
            project = w.project;
            projectName = w.projectName;
            drafts.putAll(w.drafts);
            if (w.session != null) conversation(w.session);
            else if (project != null) sessions();
            else projects();
        } else if (remote != null) projects();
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

    private void rememberDraft() {
        if (session != null && input != null) {
            String draft = input.getText().toString();
            if (draft.isEmpty()) drafts.remove(session);
            else drafts.put(session, draft);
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
        input = search = null;
        title = detail = noResults = null;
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
        if (detail != null && remote != null && session == null) {
            boolean online = !failed && value.isEmpty();
            detail.setTextColor(online ? positive : muted);
            detail.setText((online ? "●  " : "") + connection());
        }
        status.setText(value);
        status.setTextColor(failed ? error : muted);
        status.setVisibility(value.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void pairing() {
        screen();
        project = null;
        drafts.clear();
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
                    projects();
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

    private void header(String name, Runnable refresh) {
        LinearLayout bar = layout(false);
        bar.setPadding(dp(6), dp(4), dp(6), dp(4));
        if (project == null) {
            ImageView brand = icon(R.drawable.moon_cat, ink, 48);
            brand.setPadding(dp(7), dp(7), dp(7), dp(7));
            bar.addView(brand);
        } else bar.addView(tool(R.drawable.ic_back, "返回", this::onBackPressed));
        LinearLayout labels = layout(true);
        labels.setPadding(dp(6), 0, dp(6), 0);
        title = line(name, 17, ink, true);
        detail = line(session == null ? "●  " + connection() : projectName, 12,
                session == null ? positive : muted, false);
        add(labels, title, 0);
        add(labels, detail, 1);
        flex(bar, labels);
        if (project == null) {
            bar.addView(tool(R.drawable.ic_desktop, "断开电脑连接", () -> {
                if (!writing) disconnect();
            }));
        }
        bar.addView(tool(R.drawable.ic_refresh, "刷新", () -> {
            if (!writing && !loading) refresh.run();
        }));
        add(root, bar, 0);
        if (session == null) {
            TextView heading = text(project == null ? "项目" : "会话", 26, ink, true);
            heading.setPadding(dp(20), 0, dp(20), 0);
            add(root, heading, 14);
            searchBox();
        }
        add(root, status, 2);
        content();
    }

    private String connection() {
        return (remote instanceof InternetRemote ? "公网" : "局域网") + " · " + remote.computer;
    }

    private void searchBox() {
        LinearLayout row = layout(false);
        row.setBackground(box(soft, 24));
        row.setPadding(dp(14), 0, 0, 0);
        row.addView(icon(R.drawable.ic_search, muted, 20));
        search = field(project == null ? "搜索项目" : "搜索已加载的会话");
        search.setSingleLine();
        search.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        flex(row, search);
        ImageButton clear = tool(R.drawable.ic_close, "清空搜索", () -> search.setText(""));
        clear.setBackground(null);
        clear.setVisibility(View.INVISIBLE);
        row.addView(clear);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.setMargins(dp(18), dp(12), dp(18), dp(8));
        root.addView(row, p);
        noResults = centered("", 15, muted, false);
        noResults.setVisibility(View.GONE);
        noResults.setPadding(0, dp(14), 0, 0);
        add(list, noResults, 0);
        watch(search, () -> {
            clear.setVisibility(search.length() == 0 ? View.INVISIBLE : View.VISIBLE);
            filter();
            scroll.scrollTo(0, 0);
        });
    }

    private void filter() {
        String q = search.getText().toString().trim().toLowerCase(Locale.ROOT);
        boolean found = false;
        for (int i = 0; i < list.getChildCount(); i++) {
            View row = list.getChildAt(i);
            if (!(row.getTag() instanceof String key)) continue;
            boolean show = key.contains(q);
            row.setVisibility(show ? View.VISIBLE : View.GONE);
            found |= show;
        }
        noResults.setText(!q.isEmpty() ? "没有匹配的结果"
                : project == null ? "请先在电脑上创建项目" : "还没有会话，点下方按钮开始");
        noResults.setVisibility(found || loading ? View.GONE : View.VISIBLE);
    }

    private void row(String name, String preview, String state, Runnable tap) {
        LinearLayout row = layout(false);
        row.setPadding(dp(8), dp(14), dp(8), dp(14));
        boolean busy = state.equals("running");
        boolean failed = state.equals("failed");
        row.addView(icon(project == null ? R.drawable.ic_folder : R.drawable.ic_chat,
                busy ? positive : muted, 21));
        LinearLayout body = layout(true);
        body.setPadding(dp(14), 0, dp(8), 0);
        add(body, line(name, 16, ink, true), 0);
        if (!preview.isEmpty()) add(body, line(preview, 14, muted, false), 4);
        flex(row, body);
        if (busy || failed) row.addView(text(busy ? "● 执行中" : "失败", 12, busy ? positive : error, false));
        else row.addView(icon(R.drawable.ic_chevron, muted, 16));
        row.setTag((name + "\n" + preview).toLowerCase(Locale.ROOT));
        clickable(row, paper, 14, () -> {
            if (!writing) tap.run();
        });
        add(list, row, 0);
    }

    private void projects() {
        screen();
        project = null;
        header("我的电脑", this::loadProjects);
        loadProjects();
    }

    private void loadProjects() {
        feedback("正在读取项目…", false);
        request(false, () -> remote.call("projects"), r -> {
            feedback("", false);
            JSONArray items = r.getJSONArray("projects");
            list.removeViews(1, list.getChildCount() - 1); // Keep the search placeholder.
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.getJSONObject(i);
                row(item.getString("name"), "", "", () -> {
                    project = item.optString("id");
                    projectName = item.optString("name");
                    sessions();
                });
            }
            filter();
        });
    }

    private void sessions() {
        screen();
        header(projectName, () -> loadPage(""));
        TextView create = button("新建会话", R.drawable.ic_edit, true, () -> {
            if (writing) return;
            String id = project;
            feedback("正在新建会话…", false);
            request(true, () -> remote.call("create", "project", id),
                    r -> conversation(r.getString("id")));
        });
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
        p.gravity = Gravity.CENTER_HORIZONTAL;
        p.setMargins(0, dp(8), 0, dp(16));
        create.setPadding(dp(26), dp(14), dp(26), dp(14));
        root.addView(create, p);
        loadPage("");
    }

    private void loadPage(String cursor) {
        String id = project;
        feedback("正在读取会话…", false);
        request(false, () -> remote.call("sessions", "project", id, "cursor", cursor), r -> {
            feedback("", false);
            JSONArray items = r.getJSONArray("sessions");
            if (cursor.isEmpty()) list.removeViews(1, list.getChildCount() - 1);
            else list.removeViewAt(list.getChildCount() - 1);
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.getJSONObject(i);
                String sub = item.optString("preview").replaceFirst("^#{1,6} +", "");
                row(item.getString("title"), sub, item.optString("status"),
                        () -> conversation(item.optString("id")));
            }
            String next = r.optString("cursor");
            if (!next.isEmpty()) add(list, button("加载更多", 0, false, () -> {
                if (!loading && !writing) loadPage(next);
            }), 12);
            filter();
        });
    }

    private void conversation(String id) {
        screen();
        session = id;
        run = snapshot = version = "";
        header("会话", this::readSession);
        feedback("正在同步…", false);
        list.setPadding(dp(20), dp(8), dp(20), dp(12));
        LinearLayout compose = layout(true);
        GradientDrawable border = box(paper, 26);
        border.setStroke(dp(1), stroke);
        compose.setBackground(border);
        compose.setElevation(dp(3));
        compose.setPadding(dp(6), dp(4), dp(6), dp(4));
        input = field("给轻喵发送任务");
        input.setText(drafts.getOrDefault(id, ""));
        input.setSelection(input.length());
        input.setMaxLines(getResources().getConfiguration().screenHeightDp < 550 ? 2 : 4);
        add(compose, input, 0);
        LinearLayout controls = layout(false);
        LinearLayout context = layout(false);
        context.setPadding(dp(12), 0, dp(10), 0);
        context.setMinimumHeight(dp(48));
        context.addView(icon(R.drawable.ic_folder, muted, 17));
        TextView label = line(projectName, 13, muted, false);
        label.setPadding(dp(7), 0, dp(6), 0);
        context.addView(label, new LinearLayout.LayoutParams(-2, -2, 1));

        context.addView(icon(R.drawable.ic_down, muted, 14));
        context.setContentDescription("切换项目，当前为" + projectName);
        clickable(context, paper, 20, () -> { if (!writing) projects(); });
        LinearLayout slot = layout(false);
        slot.addView(context, new LinearLayout.LayoutParams(-2, -2));
        flex(controls, slot);
        action = tool(R.drawable.ic_send, "发送", this::submit);
        controls.addView(action);
        add(compose, controls, 0);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.setMargins(dp(14), dp(6), dp(14), dp(12));
        root.addView(compose, p);
        watch(input, this::updateAction);
        updateAction();
        scroll.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (ob > ot && b - t < ob - ot && list.getHeight() - scroll.getScrollY() <= ob - ot + dp(64))
                scrollToEnd();
        });
        readSession();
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

    private void updateAction() {
        boolean busy = !run.isEmpty();
        boolean enabled = !writing && !snapshot.isEmpty()
                && (busy || !input.getText().toString().trim().isEmpty());
        action.setEnabled(enabled);
        action.setImageResource(busy ? R.drawable.ic_stop : R.drawable.ic_send);
        action.setContentDescription(busy ? "停止任务" : "发送");
        action.setColorFilter(enabled ? paper : muted);
        action.setBackground(new InsetDrawable(box(enabled ? ink : soft, 22), dp(4)));
    }

    private void welcome() {
        list.setGravity(Gravity.CENTER);
        list.addView(icon(R.drawable.moon_cat, ink, 64));
        add(list, centered("想让轻喵做点什么？", 23, ink, true), 16);
        add(list, centered("任务将在「" + remote.computer + "」上执行", 14, muted, false), 6);
        suggestion("梳理项目进展", "请梳理当前项目的进展，列出已完成的工作和接下来的重点。", 26);
        suggestion("总结项目文档", "请阅读当前项目的主要文档，提炼核心内容和待确认的问题。", 10);
    }

    private void suggestion(String label, String prompt, int gap) {
        TextView v = button(label, 0, false, () -> {
            if (writing) return;
            if (input.length() > 0) input.append("\n");
            input.append(prompt);
            input.requestFocus();
            getSystemService(InputMethodManager.class).showSoftInput(input, 0);
        });
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
        p.gravity = Gravity.CENTER_HORIZONTAL;
        p.topMargin = dp(gap);
        list.addView(v, p);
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
        if (loading || writing || session == null) return;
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
                    JSONObject item = run.isEmpty() ? null : r.optJSONObject("decision");
                    if (item != null) label = "等待你选择";
                    else if (!run.isEmpty()) label = "执行中  ·  工具调用 " + r.optInt("tools") + " 次";
                    feedback(!run.isEmpty() && !r.has("decision")
                            ? "此电脑端暂不支持同步提问，如有等待请在电脑上查看。" : "", false);
                    detail.setText(label);
                    detail.setTextColor(state.equals("failed") ? error : run.isEmpty() ? muted : positive);
                    input.setEnabled(true);
                    input.setHint(item != null ? "请在问题卡片中回答" :
                            run.isEmpty() ? "给轻喵发送任务" : "可先写下下一条任务");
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
            v.setBackground(box(soft, 20));
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
            p.gravity = Gravity.END;
            p.setMargins(dp(36), dp(16), 0, 0);
            list.addView(v, p);
            return;
        }
        LinearLayout reply = layout(true);
        add(list, reply, 16);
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
            add(reply, show, 14);
        }
        if (!value.isEmpty()) {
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
                                            scheduleRetry(e, session == null
                                                    ? () -> loadPage("") : this::readSession);
                                            msg = "未收到确认，正在刷新结果，请勿重复提交";
                                        } else {
                                            // Keep the list cursor but invalidate the chat version.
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
        if (session != null) sessions();
        else if (project != null) projects();
        else super.onBackPressed();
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
        if (preview != null && preview.isShowing()) preview.pauseMedia();
        getSystemService(ConnectivityManager.class).unregisterNetworkCallback(networkCallback);
        networkCallback = null;
        ui.removeCallbacks(retry);
        ui.removeCallbacks(poll);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (preview != null) preview.dismiss();
        worker.shutdownNow();
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
