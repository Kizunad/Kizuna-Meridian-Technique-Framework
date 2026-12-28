package dev.kizuna.meridian.technique.fabric;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueSlot;
import dev.kizuna.meridian.technique.server.TechniqueCatalogManifest;
import dev.kizuna.meridian.technique.server.TechniqueMeridianText;
import dev.kizuna.meridian.technique.server.TechniqueMeridianText.Channel;
import dev.kizuna.meridian.technique.server.TechniqueScrollText;
import dev.kizuna.meridian.technique.server.TechniqueScrollText.Line;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/** 卷轴数值行和式说明的语言键：中文模板与代码里的回落逐字相同，英文成对且不夹汉字。 */
public final class TechniqueScrollLanguageTest {
    private static final Pattern CJK = Pattern.compile("[\\u3400-\\u4dbf\\u4e00-\\u9fff\\uf900-\\ufaff\\u3000-\\u303f\\uff00-\\uffef]");
    /** 只在物品提示里用、不经目录投影的两个分隔符。 */
    private static final Map<String, String> CLIENT_ONLY = Map.of(
            TechniqueScrollText.PREFIX + "summary.colon", "：",
            TechniqueScrollText.PREFIX + "summary.comma", "，",
            TechniqueScrollText.PREFIX + "list_separator", "、");

    @Test
    public void chineseTemplatesMatchTheFallbacksSoChineseScreensStayTheSame() throws IOException {
        // 覆盖每一种数值行、手持、费用和境界写法，收集所有用到的键和中文模板。
        Map<String, String> used = new TreeMap<>(CLIENT_ONLY);
        var catalog = TechniqueCatalogManifest.parseText("scroll_lang", """
                schema_version: 1 namespace: "sample"
                definitions { id: "sample:move" version: 1 minimum_realm: WANDERING_QI
                  cost { qi { amount { value: 2.5 unit: QI } distribution: EACH }
                    qi { amount { value: 0.3 unit: QI } distribution: BY_BALANCE
                      matching: ATTRIBUTE_AT_LEAST_PHASE attribute: "meridian:metal" phase: FREE }
                    qi { amount { value: 1 unit: QI } distribution: BY_BALANCE
                      matching: ATTRIBUTE_AT_LEAST_PHASE attribute: "sample:void" phase: FREE } }
                  phases { warmup_millis: 280 active_millis: 20 recovery_millis: 200 }
                  effects { impulse {} } effects { weapon_strike {} } }
                definitions { id: "sample:hold" version: 1
                  phases { warmup_millis: 100 recovery_millis: 100 active_duration: ACTIVE_DURATION_UNTIL_RELEASE } }
                definitions { id: "sample:bow" version: 1 projectile_weapon: BOW minimum_realm: TRUE_QI }
                definitions { id: "sample:crossbow" version: 1 projectile_weapon: CROSSBOW }
                definitions { id: "sample:drink" version: 1 brew_item { physical_uses: DRINK } }
                definitions { id: "sample:splash" version: 1 brew_item { physical_uses: SPLASH } }
                definitions { id: "sample:either" version: 1 brew_item { physical_uses: DRINK physical_uses: SPLASH } }
                """);
        for (var definition : catalog.getDefinitionsList()) {
            TechniqueScrollText.detailLines(definition).forEach(line -> collect(line, used));
            collect(TechniqueScrollText.summaryLine(definition), used);
        }
        for (int realm = 1; realm <= 6; realm++) {
            collect(TechniqueScrollText.realm(realm), used);
        }
        for (String element : new String[] {"metal", "wood", "water", "fire", "earth"}) {
            collect(TechniqueScrollText.element("meridian:" + element), used);
        }
        collectRefusals(used);
        JsonObject zh = lang("zh_cn");
        JsonObject en = lang("en_us");
        for (var entry : used.entrySet()) {
            assertTrue("zh_cn 缺 " + entry.getKey(), zh.has(entry.getKey()));
            assertEquals("zh_cn 模板和代码回落不一致：" + entry.getKey(), entry.getValue(),
                    zh.get(entry.getKey()).getAsString());
            assertTrue("en_us 缺 " + entry.getKey(), en.has(entry.getKey()));
            String english = en.get(entry.getKey()).getAsString();
            assertFalse("en_us 夹了汉字：" + entry.getKey() + " = " + english, CJK.matcher(english).find());
            assertEquals("占位符个数不同：" + entry.getKey(), placeholders(entry.getValue()), placeholders(english));
        }
        for (String key : zh.keySet()) {
            if (key.startsWith(TechniqueScrollText.PREFIX)) {
                assertTrue("zh_cn 有代码不用的键 " + key, used.containsKey(key));
            }
            if (key.startsWith(TechniqueMeridianText.NAME)) {
                assertTrue("en_us 缺 " + key, en.has(key));
                assertFalse("en_us 夹了汉字：" + key, CJK.matcher(en.get(key).getAsString()).find());
            }
        }
    }

    @Test
    public void descriptionPrefersTheLanguageEntryAndFallsBackToTheCatalogText() {
        // 键由式 ID 机械推出；缺键、空串或语言返回键名本身时都显示目录说明，不显示键名或空白。
        String id = "sample:deep/form";
        assertEquals("technique.sample.deep.form.description", TechniqueScrollText.descriptionKey(id));
        Function<String, String> english = Map.of("technique.sample.deep.form.description", "Sink the qi.")::get;
        assertEquals("Sink the qi.", TechniqueScrollText.description(id, "沉气。", english));
        assertEquals("沉气。", TechniqueScrollText.description(id, "沉气。", key -> key));
        assertEquals("沉气。", TechniqueScrollText.description(id, "沉气。", key -> null));
        assertEquals("沉气。", TechniqueScrollText.description(id, "沉气。", key -> " "));
    }

    private static void collectRefusals(Map<String, String> used) {
        // 经脉走不通的四种说法都收进来；统称的键由身体附属提供，不在这个语言包里。
        var lung = new Channel("left_lung_meridian", "左手太阴肺经");
        var heart = new Channel("right_heart_meridian", "右手少阴心经");
        var ren = new Channel("ren", "任脉");
        var many = List.of(lung, heart, ren, new Channel("du", "督脉"), new Channel("dai", "带脉"));
        var arms = TechniqueSlot.newBuilder().addTags("human:hand_meridian").setMinimumCount(2).build();
        collect(TechniqueMeridianText.closed(arms, List.of(), many), used);
        collect(TechniqueMeridianText.closed(arms, List.of(lung), List.of(heart, ren)), used);
        collect(TechniqueMeridianText.closed(arms, List.of(lung), List.of(heart)), used);
        collect(TechniqueMeridianText.severed(many), used);
        used.keySet().removeIf(key -> key.startsWith("meridian_tag."));
    }

    private static void collect(Line line, Map<String, String> used) {
        if (!line.joined()) {
            String previous = used.put(line.key(), line.zh());
            assertTrue("同一个键两种中文：" + line.key(), previous == null || previous.equals(line.zh()));
        }
        for (Object argument : line.args()) {
            if (argument instanceof Line nested) {
                collect(nested, used);
            }
        }
    }

    private static int placeholders(String template) {
        int count = 0;
        for (int index = template.indexOf("%s"); index >= 0; index = template.indexOf("%s", index + 2)) {
            count++;
        }
        return count;
    }

    private static JsonObject lang(String locale) throws IOException {
        String path = "/assets/meridian_technique/lang/" + locale + ".json";
        try (InputStream stream = TechniqueScrollLanguageTest.class.getResourceAsStream(path)) {
            assertNotNull(path, stream);
            return JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }
}
