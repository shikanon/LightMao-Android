package dev.lightmao.remote;

import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.method.LinkMovementMethod;
import android.text.style.*;
import android.view.Gravity;
import android.view.View;
import android.widget.*;

import org.commonmark.ext.gfm.tables.TableBlock;
import org.commonmark.ext.gfm.tables.TableCell;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.node.*;
import org.commonmark.parser.Parser;

import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

// Native views only. Links can open entries in the desktop's manifest, never arbitrary URLs.
final class MessageText {
    private static final Parser PARSER = Parser.builder()
            .extensions(Collections.singletonList(TablesExtension.create())).build();
    private final MaoActivity a;
    private final List<String> files;
    private final Consumer<String> open;
    private int budget = 1200;

    MessageText(MaoActivity a, List<String> files, Consumer<String> open) {
        this.a = a;
        this.files = files;
        this.open = open;
    }

    void render(LinearLayout parent, String raw) {
        blocks(parent, PARSER.parse(raw), 0);
        if (budget <= 0) a.add(parent, a.text("内容较长，完整排版请在电脑查看", 14, a.muted, false), 8);
    }

    private void blocks(LinearLayout parent, Node container, int depth) {
        if (depth > 12) { budget = 0; return; }
        for (Node n = container.getFirstChild(); n != null && --budget > 0; n = n.getNext()) {
            int gap = n.getPrevious() == null ? 0 : 10;
            if (n instanceof ThematicBreak) {
                View rule = new View(a);
                rule.setBackgroundColor(a.stroke);
                a.add(parent, rule, 16);
                rule.getLayoutParams().height = a.dp(1);
            } else if (n instanceof BlockQuote) {
                LinearLayout row = a.layout(false), body = a.layout(true);
                View bar = new View(a);
                bar.setBackgroundColor(a.positive);
                row.addView(bar, new LinearLayout.LayoutParams(a.dp(3), -1));
                body.setPadding(a.dp(12), a.dp(8), a.dp(8), a.dp(8));
                body.setBackgroundColor(a.soft);
                a.flex(row, body);
                blocks(body, n, depth + 1);
                a.add(parent, row, gap);
            } else if (n instanceof ListBlock) {
                int index = n instanceof OrderedList ol && ol.getMarkerStartNumber() != null
                        ? ol.getMarkerStartNumber() : 1;
                for (Node item = n.getFirstChild(); item != null && --budget > 0; item = item.getNext()) {
                    LinearLayout row = a.layout(false), body = a.layout(true);
                    row.setGravity(Gravity.TOP);
                    row.setBaselineAligned(false);
                    row.addView(a.text(n instanceof OrderedList ? (index++) + ".  " : " •  ", 16, a.ink, false));
                    a.flex(row, body);
                    blocks(body, item, depth + 1);
                    a.add(parent, row, item == n.getFirstChild() ? gap : 4);
                }
            } else if (n instanceof TableBlock) {
                table(parent, n, gap);
            } else if (n instanceof FencedCodeBlock || n instanceof IndentedCodeBlock) {
                String value = n instanceof FencedCodeBlock f ? f.getLiteral() : ((IndentedCodeBlock)n).getLiteral();
                TextView code = a.text(value.replaceFirst("\n$", ""), 14, a.ink, false);
                code.setTypeface(Typeface.MONOSPACE);
                code.setTextIsSelectable(true);
                code.setPadding(a.dp(12), a.dp(10), a.dp(12), a.dp(10));
                HorizontalScrollView scroll = new HorizontalScrollView(a);
                scroll.setBackground(a.box(a.soft, 10));
                scroll.addView(code);
                a.add(parent, scroll, gap);
            } else {
                int size = n instanceof Heading h ? Math.max(17, 24 - 2 * h.getLevel()) : 16;
                TextView text = styled(n, size, n instanceof Heading);
                if (n instanceof HtmlBlock html) text.setText(html.getLiteral());
                a.add(parent, text, gap > 0 && n instanceof Heading ? 18 : gap);
            }
        }
    }

    private void table(LinearLayout parent, Node table, int gap) {
        HorizontalScrollView scroll = new HorizontalScrollView(a);
        scroll.setFillViewport(true);
        scroll.setScrollbarFadingEnabled(false);
        TableLayout grid = new TableLayout(a);
        grid.setStretchAllColumns(true);
        grid.setBackgroundColor(a.stroke);
        int edge = a.dp(1);
        grid.setPadding(edge, edge, 0, 0);
        for (Node section = table.getFirstChild(); section != null; section = section.getNext()) {
            for (Node row = section.getFirstChild(); row != null && budget > 0; row = row.getNext()) {
                TableRow line = new TableRow(a);
                for (Node c = row.getFirstChild(); c != null && --budget > 0; c = c.getNext()) {
                    TableCell cell = (TableCell)c;
                    TextView v = styled(c, 14, cell.isHeader());
                    v.setBackgroundColor(cell.isHeader() ? a.soft : a.paper);
                    v.setMinWidth(a.dp(64));
                    v.setMaxWidth(a.dp(230));
                    v.setPadding(a.dp(10), a.dp(8), a.dp(10), a.dp(8));
                    if (cell.getAlignment() == TableCell.Alignment.RIGHT) v.setGravity(Gravity.END);
                    if (cell.getAlignment() == TableCell.Alignment.CENTER) v.setGravity(Gravity.CENTER_HORIZONTAL);
                    TableRow.LayoutParams p = new TableRow.LayoutParams(-2, -1);
                    p.setMargins(0, 0, edge, edge);
                    line.addView(v, p);
                }
                grid.addView(line);
            }
        }
        scroll.addView(grid);
        a.add(parent, scroll, gap);
    }

    private TextView styled(Node node, int size, boolean bold) {
        TextView v = a.text("", size, a.ink, bold);
        SpannableStringBuilder out = new SpannableStringBuilder();
        inline(out, node, 0);
        v.setText(out);
        v.setLineSpacing(a.dp(3), 1);
        v.setTextIsSelectable(true);
        if (out.getSpans(0, out.length(), ClickableSpan.class).length > 0) {
            v.setLinkTextColor(a.positive);
            v.setMovementMethod(LinkMovementMethod.getInstance());
        }
        return v;
    }

    private void inline(SpannableStringBuilder out, Node parent, int depth) {
        if (depth > 48) return;
        for (Node n = parent.getFirstChild(); n != null; n = n.getNext()) {
            int start = out.length();
            if (n instanceof Text t) out.append(t.getLiteral());
            else if (n instanceof HtmlInline html) out.append(html.getLiteral());
            else if (n instanceof SoftLineBreak || n instanceof HardLineBreak) out.append('\n');
            else if (n instanceof Code code) {
                out.append(code.getLiteral());
                style(out, start, new TypefaceSpan("monospace"));
                style(out, start, new BackgroundColorSpan(a.soft));
                if (!(parent instanceof Link)) link(out, start, code.getLiteral());
            } else {
                inline(out, n, depth + 1);
                if (n instanceof StrongEmphasis) style(out, start, new StyleSpan(Typeface.BOLD));
                if (n instanceof Emphasis) style(out, start, new StyleSpan(Typeface.ITALIC));
                if (n instanceof Link l) link(out, start, l.getDestination());
            }
        }
    }

    private void link(SpannableStringBuilder out, int start, String target) {
        String value = android.net.Uri.decode(target).replace('\\', '/').replaceFirst("^\\./", "");
        if (value.matches("(?i)^(https?|ftp|data|javascript):.*")) return;
        String match = null;
        for (String path : files) {
            if (path.equals(value) || value.endsWith("/" + path)) { match = path; break; }
            if (path.endsWith("/" + value)) {
                if (match != null) return;
                match = path;
            }
        }
        if (match == null) return;
        String path = match;
        style(out, start, new ClickableSpan() {
            @Override public void onClick(View widget) { open.accept(path); }
        });
    }

    private static void style(SpannableStringBuilder out, int start, Object span) {
        if (out.length() > start)
            out.setSpan(span, start, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }
}
