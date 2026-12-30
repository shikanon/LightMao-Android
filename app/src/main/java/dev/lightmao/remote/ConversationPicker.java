package dev.lightmao.remote;

import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.*;
import android.widget.*;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.Locale;
import java.util.concurrent.ExecutorService;

/** The sheet browses independently of the live chat. Only a selection changes the chat. */
final class ConversationPicker extends Dialog {
    interface Select {
        void open(String project, String name, String session);
    }

    private final MaoActivity a;
    private final Remote host;
    private final ExecutorService worker;
    private final Select select;
    private final String current;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final LinearLayout rows;
    private final ScrollView scroll;
    private final EditText search;
    private final TextView heading, empty, create, more;
    private final ImageButton toggle;
    private String project, name, previous, previousName, cursor = "";
    private int generation, delay = 1000;

    ConversationPicker(MaoActivity a, Remote host, ExecutorService worker,
                       String project, String name, String current, boolean projects, Select select) {
        super(a);
        this.a = a;
        this.host = host;
        this.worker = worker;
        if (projects) {
            previous = project;
            previousName = name;
        } else {
            this.project = project;
            this.name = name;
        }
        this.current = current;
        this.select = select;
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout sheet = a.layout(true);
        sheet.setPadding(a.dp(14), a.dp(8), a.dp(14), a.dp(14));
        sheet.setBackground(a.box(a.paper, 24));
        LinearLayout top = a.layout(false);
        toggle = a.tool(R.drawable.ic_folder, "切换项目", this::toggleProjects);
        top.addView(toggle);
        heading = a.line("", 17, a.ink, true);
        a.flex(top, heading);
        top.addView(a.tool(R.drawable.ic_close, "关闭", this::dismiss));
        a.add(sheet, top, 0);

        LinearLayout bar = a.layout(false);
        bar.setBackground(a.box(a.soft, 24));
        bar.setPadding(a.dp(14), 0, 0, 0);
        bar.addView(a.icon(R.drawable.ic_search, a.muted, 20));
        search = a.field("");
        search.setSingleLine();
        search.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        a.flex(bar, search);
        ImageButton clear = a.tool(R.drawable.ic_close, "清空搜索", () -> search.setText(""));
        clear.setBackground(null);
        clear.setVisibility(View.INVISIBLE);
        bar.addView(clear);
        a.add(sheet, bar, 8);
        scroll = new ScrollView(a);
        rows = a.layout(true);
        scroll.addView(rows);
        sheet.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        empty = a.centered("", 14, a.muted, false);
        more = a.button("", 0, false, () -> load(cursor));
        create = a.button("新建会话", R.drawable.ic_edit, true, () -> open(""));
        a.add(sheet, create, 10);
        a.watch(search, () -> {
            clear.setVisibility(search.length() == 0 ? View.INVISIBLE : View.VISIBLE);
            filter();
            scroll.scrollTo(0, 0);
        });
        sheet.setFocusableInTouchMode(true);
        setContentView(sheet);
        sheet.requestFocus();
        Window window = getWindow();
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.setGravity(Gravity.BOTTOM);
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        setCanceledOnTouchOutside(true);
    }

    @Override protected void onStart() {
        super.onStart();
        int height = a.getResources().getConfiguration().screenHeightDp;
        getWindow().setLayout(-1, a.dp(Math.min(700, Math.round(height * 0.78f))));
        browse(project, name);
    }

    @Override protected void onStop() {
        ++generation;
        ui.removeCallbacksAndMessages(null);
        super.onStop();
    }

    private void toggleProjects() {
        if (project == null) {
            if (previous != null) browse(previous, previousName);
        } else {
            previous = project;
            previousName = name;
            browse(null, null);
        }
    }

    private void browse(String id, String label) {
        project = id;
        name = label;
        boolean projects = id == null;
        heading.setText(projects ? "切换项目" : label);
        toggle.setImageResource(projects ? R.drawable.ic_back : R.drawable.ic_folder);
        toggle.setContentDescription(projects ? "返回会话" : "切换项目");
        toggle.setVisibility(projects && previous == null ? View.GONE : View.VISIBLE);
        heading.setOnClickListener(v -> toggleProjects());
        create.setVisibility(projects ? View.GONE : View.VISIBLE);
        search.setHint(projects ? "搜索项目" : "搜索已加载的会话");
        rows.removeAllViews();
        a.add(rows, empty, 20);
        a.add(rows, more, 10);
        search.setText("");
        delay = 1000;
        load("");
    }

    private void load(String page) {
        final int ticket = ++generation;
        final String target = project;
        cursor = page;
        more.setVisibility(View.VISIBLE);
        more.setEnabled(false);
        more.setText("正在加载…");
        filter();
        worker.submit(() -> {
            try {
                JSONObject result = target == null ? host.call("projects")
                        : host.call("sessions", "project", target, "cursor", page);
                JSONArray items = result.getJSONArray(target == null ? "projects" : "sessions");
                ui.post(() -> {
                    if (ticket != generation) return;
                    delay = 1000;
                    rows.removeView(more);
                    for (int i = 0; i < items.length(); i++) {
                        JSONObject item = items.optJSONObject(i);
                        if (item != null && !item.optString("id").isEmpty()) row(item);
                    }
                    cursor = result.optString("cursor");
                    more.setText("加载更多");
                    more.setEnabled(true);
                    more.setVisibility(cursor.isEmpty() ? View.GONE : View.VISIBLE);
                    a.add(rows, more, 10);
                    filter();
                });
            } catch (Exception e) {
                ui.post(() -> {
                    if (ticket != generation) return;
                    boolean retry = host instanceof InternetRemote && e instanceof IOException
                            && !(e instanceof Remote.Failure);
                    more.setText(retry ? "连接中断，点此立即重试" : "读取失败，点此重试");
                    more.setEnabled(true);
                    if (retry) {
                        ui.postDelayed(() -> { if (ticket == generation) load(page); }, delay);
                        delay = Math.min(delay * 2, 15000);
                    }
                });
            }
        });
    }

    private void row(JSONObject item) {
        String id = item.optString("id");
        boolean projects = project == null;
        String title = item.optString(projects ? "name" : "title");
        String sub = item.optString("preview").replaceFirst("^#{1,6} +", "");
        boolean busy = item.optString("status").equals("running");
        LinearLayout row = a.layout(false);
        row.setPadding(a.dp(12), a.dp(13), a.dp(10), a.dp(13));
        row.addView(a.icon(projects ? R.drawable.ic_folder : R.drawable.ic_chat,
                busy ? a.positive : a.muted, 20));
        LinearLayout body = a.layout(true);
        body.setPadding(a.dp(12), 0, a.dp(8), 0);
        a.add(body, a.line(title, 16, a.ink, true), 0);
        if (!sub.isEmpty()) a.add(body, a.line(sub, 13, a.muted, false), 4);
        a.flex(row, body);
        if (busy) row.addView(a.text("执行中", 12, a.positive, false));
        else if ("failed".equals(item.optString("status"))) row.addView(a.text("失败", 12, a.error, false));
        else row.addView(a.icon(R.drawable.ic_chevron, a.muted, 16));
        row.setTag((title + "\n" + sub).toLowerCase(Locale.ROOT));
        boolean selected = !projects && id.equals(current);
        row.setSelected(selected);
        a.clickable(row, selected ? a.soft : a.paper, 16, () -> {
            if (projects) browse(id, title);
            else open(id);
        });
        a.add(rows, row, 4);
    }

    private void filter() {
        String q = search.getText().toString().trim().toLowerCase(Locale.ROOT);
        boolean found = false;
        for (int i = 0; i < rows.getChildCount(); i++) {
            View row = rows.getChildAt(i);
            if (!(row.getTag() instanceof String key)) continue;
            boolean show = key.contains(q);
            row.setVisibility(show ? View.VISIBLE : View.GONE);
            found |= show;
        }
        empty.setText(!q.isEmpty() ? "没有匹配的结果" :
                project == null ? "请先在电脑上创建项目" : "还没有会话");
        empty.setVisibility(found || more.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
    }

    private void open(String id) {
        dismiss();
        select.open(project, name, id);
    }
}
