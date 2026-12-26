package dev.lightmao.remote;

import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

// Render common Agent formatting as native, selectable text. Never load remote content.
final class MessageText {
    private static final Pattern INLINE = Pattern.compile("\\*\\*([^*]+)\\*\\*|`([^`]+)`");

    static CharSequence format(String raw) {
        SpannableStringBuilder out = new SpannableStringBuilder();
        boolean code = false;
        for (String line : raw.split("\n", -1)) {
            if (line.startsWith("```")) {
                code = !code;
                continue;
            }
            if (out.length() > 0) out.append('\n');
            int start = out.length();
            if (code) {
                out.append(line);
                style(out, start, new TypefaceSpan("monospace"));
                continue;
            }
            boolean heading = line.matches("#{1,6} .*");
            if (heading) line = line.substring(line.indexOf(' ') + 1);
            if (line.startsWith("- ")) line = "•  " + line.substring(2);
            Matcher m = INLINE.matcher(line);
            int pos = 0;
            while (m.find()) {
                out.append(line, pos, m.start());
                int from = out.length();
                if (m.group(1) != null) {
                    out.append(m.group(1));
                    style(out, from, new StyleSpan(Typeface.BOLD));
                } else {
                    out.append(m.group(2));
                    style(out, from, new TypefaceSpan("monospace"));
                }
                pos = m.end();
            }
            out.append(line, pos, line.length());
            if (heading) {
                style(out, start, new StyleSpan(Typeface.BOLD));
                style(out, start, new RelativeSizeSpan(1.12f));
            }
        }
        return out;
    }

    private static void style(SpannableStringBuilder out, int start, Object span) {
        if (out.length() > start)
            out.setSpan(span, start, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }
}
