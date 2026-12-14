package dev.kizuna.meridian.technique.fabric.client;

import static org.junit.Assert.assertEquals;

import java.util.List;
import java.util.function.ToIntFunction;
import org.junit.Test;

public class TechniqueScrollWrapTest {
    /** 每个字宽 1，半角空格也算 1，和原版按字累加的算法同形。 */
    private static final ToIntFunction<String> WIDTH = String::length;

    @Test
    public void plainTextBreaksLikeTheVanillaGreedySplit() {
        assertEquals(List.of("猎户照着琢磨", "收腹提胯"), TechniqueScrollWrap.lines("猎户照着琢磨收腹提胯", 6, WIDTH));
        assertEquals(List.of("one two", "three"), TechniqueScrollWrap.lines("one two three", 9, WIDTH));
        assertEquals(List.of("a", "", "b"), TechniqueScrollWrap.lines("a\n\nb", 9, WIDTH));
    }

    @Test
    public void closingPunctuationNeverStartsALine() {
        assertEquals(List.of("猎户照着琢", "磨，收腹提胯"), TechniqueScrollWrap.lines("猎户照着琢磨，收腹提胯", 6, WIDTH));
        assertEquals(List.of("看了一", "眼」。走"), TechniqueScrollWrap.lines("看了一眼」。走", 5, WIDTH));
    }

    @Test
    public void openingBracketNeverEndsALine() {
        assertEquals(List.of("施放：1", "（起手）"), TechniqueScrollWrap.lines("施放：1（起手）", 5, WIDTH));
    }

    @Test
    public void numberStaysWithItsUnit() {
        assertEquals(List.of("（起手 1.05 / 收势", "0.2 秒）"),
                TechniqueScrollWrap.lines("（起手 1.05 / 收势 0.2 秒）", 17, WIDTH));
        assertEquals(List.of("冷却", "12秒"), TechniqueScrollWrap.lines("冷却12秒", 3, WIDTH));
        assertEquals(List.of("wind-up 0.28 /", "strike 0"), TechniqueScrollWrap.lines("wind-up 0.28 / strike 0", 15, WIDTH));
    }

    @Test
    public void givesUpWhenTheRuleWouldEmptyTheLine() {
        assertEquals(List.of("，", "，"), TechniqueScrollWrap.lines("，，", 1, WIDTH));
    }
}
