package dev.kizuna.meridian.technique.fabric.world;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/** 功法框架登记的声音事件：每个都有两种语言的字幕，引用的文件都在，一个文件不被两个事件共用（不借别的事件的声音）。 */
public final class TechniqueSoundAssetsTest {
    private static final String SOUNDS = "/assets/meridian_technique/sounds.json";
    private static final String NAMESPACE = "meridian_technique:";
    private static final List<String> LANGS = List.of("zh_cn", "en_us");
    private static final List<String> SETTLE =
            List.of("push", "pull", "retreat", "swap", "punish", "intercept", "parry");

    @Test
    public void everyEventHasSubtitlesAndItsOwnExistingFiles() throws IOException {
        // 逐个事件查字幕和文件；记下每个文件归哪个事件，第二个事件再用就失败。
        JsonObject sounds = json(SOUNDS);
        Map<String, String> owner = new HashMap<>();
        for (Map.Entry<String, JsonElement> event : sounds.entrySet()) {
            JsonObject body = event.getValue().getAsJsonObject();
            String subtitle = body.get("subtitle").getAsString();
            for (String lang : LANGS) {
                JsonObject strings = json("/assets/meridian_technique/lang/" + lang + ".json");
                assertTrue(event.getKey() + " 缺 " + lang + " 字幕 " + subtitle, strings.has(subtitle));
            }
            for (JsonElement sound : body.getAsJsonArray("sounds")) {
                String name = sound.isJsonPrimitive() ? sound.getAsString()
                        : sound.getAsJsonObject().get("name").getAsString();
                if (!name.startsWith(NAMESPACE)) {
                    continue;
                }
                String file = "/assets/meridian_technique/sounds/" + name.substring(NAMESPACE.length()) + ".ogg";
                assertTrue("缺声音文件 " + file, exists(file));
                String previous = owner.putIfAbsent(file, event.getKey());
                assertTrue(file + " 被 " + previous + " 和 " + event.getKey() + " 共用", previous == null);
            }
        }
    }

    @Test
    public void everySettleCueIsRegisteredWithOneFileOfItsOwn() throws IOException {
        // 站位、加重、截击、瞬格的七声都登记了，每个事件正好一个文件，在 settle 池里、和事件同名。
        JsonObject sounds = json(SOUNDS);
        for (String cue : SETTLE) {
            JsonObject body = sounds.getAsJsonObject("settle." + cue);
            assertNotNull("没登记 settle." + cue, body);
            assertEquals(1, body.getAsJsonArray("sounds").size());
            assertEquals(NAMESPACE + "pool/settle/" + cue, body.getAsJsonArray("sounds").get(0).getAsString());
        }
    }

    private static boolean exists(String resource) throws IOException {
        // 类路径上找得到就算在。
        try (InputStream stream = TechniqueSoundAssetsTest.class.getResourceAsStream(resource)) {
            return stream != null;
        }
    }

    private static JsonObject json(String resource) throws IOException {
        // 从测试类路径读 JSON，缺了直接失败。
        try (InputStream stream = TechniqueSoundAssetsTest.class.getResourceAsStream(resource)) {
            assertNotNull("缺资源 " + resource, stream);
            return JsonParser.parseString(new String(stream.readAllBytes(), StandardCharsets.UTF_8))
                    .getAsJsonObject();
        }
    }
}
