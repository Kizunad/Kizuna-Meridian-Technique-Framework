package dev.kizuna.meridian.technique.fabric.client;

import java.util.ArrayList;
import java.util.List;
import java.util.function.ToIntFunction;

/**
 * 读卷页的换行：先照原版字体的贪心折行（有空格折在空格，没空格折在字间），再加中文排版禁则：
 * 句读和收尾括号不落行首，开头括号不落行尾，数字和后面的单位不拆开。
 * 违反时把断点往前挪（多带几个字下去），不把字挤出纸边；挪到行空了就照原样折。
 */
public final class TechniqueScrollWrap {
    /** 不能出现在行首的字。 */
    static final String NO_LINE_START = "，。、；：！？）」』》,.;:!?)";
    /** 不能出现在行尾的字。 */
    static final String NO_LINE_END = "（「『《(";
    /** 跟在数字后面不能和数字拆开的单位。 */
    static final String UNITS = "秒格倍刻息点层次成%sx×";

    private TechniqueScrollWrap() {
    }

    public static List<String> lines(String text, int maxWidth, ToIntFunction<String> width) {
        List<String> lines = new ArrayList<>();
        for (String paragraph : text.split("\n", -1)) {
            wrapParagraph(paragraph, Math.max(1, maxWidth), width, lines);
        }
        return lines;
    }

    private static void wrapParagraph(String text, int maxWidth, ToIntFunction<String> width, List<String> lines) {
        int start = 0;
        if (text.isEmpty()) {
            lines.add("");
            return;
        }
        while (start < text.length()) {
            int overflow = overflowIndex(text, start, maxWidth, width);
            if (overflow >= text.length()) {
                lines.add(text.substring(start));
                return;
            }
            int space = text.lastIndexOf(' ', overflow);
            int lineEnd;
            int next;
            if (space > start) {
                lineEnd = space;
                next = space + 1;
            } else {
                lineEnd = Math.max(start + 1, overflow);
                next = lineEnd;
            }
            int moved = obeyRules(text, start, next);
            if (moved != next) {
                next = moved;
                lineEnd = text.charAt(next - 1) == ' ' ? next - 1 : next;
            }
            lines.add(text.substring(start, lineEnd));
            start = next;
        }
    }

    /** 从 start 起第一个放不下的字的下标；全放得下就返回文本长度。 */
    private static int overflowIndex(String text, int start, int maxWidth, ToIntFunction<String> width) {
        for (int end = start + 1; end <= text.length(); end++) {
            if (width.applyAsInt(text.substring(start, end)) > maxWidth) {
                return end - 1;
            }
        }
        return text.length();
    }

    /** 下一行从 next 起；违反禁则就往前挪，挪到本行只剩空白时放弃。 */
    private static int obeyRules(String text, int start, int next) {
        int candidate = next;
        for (int guard = 0; guard < 16; guard++) {
            int fixed = fixOnce(text, candidate);
            if (fixed == candidate) {
                break;
            }
            candidate = fixed;
        }
        if (candidate == next || text.substring(start, candidate).isBlank()) {
            return next;
        }
        return candidate;
    }

    private static int fixOnce(String text, int next) {
        if (next <= 0 || next >= text.length()) {
            return next;
        }
        char first = text.charAt(next);
        int lastIndex = text.charAt(next - 1) == ' ' ? next - 2 : next - 1;
        if (lastIndex < 0) {
            return next;
        }
        char last = text.charAt(lastIndex);
        if (NO_LINE_START.indexOf(first) >= 0 || NO_LINE_END.indexOf(last) >= 0) {
            return lastIndex;
        }
        boolean spaced = lastIndex != next - 1;
        boolean unit = UNITS.indexOf(first) >= 0 && (!spaced || first > 0x7f);
        if (isNumber(last) && (unit || (!spaced && isNumber(first)))) {
            int numberStart = lastIndex;
            while (numberStart > 0 && isNumber(text.charAt(numberStart - 1))) {
                numberStart--;
            }
            return numberStart;
        }
        return next;
    }

    private static boolean isNumber(char c) {
        return (c >= '0' && c <= '9') || c == '.';
    }
}
