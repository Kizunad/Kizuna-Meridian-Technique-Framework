package dev.kizuna.meridian.technique.fabric.world;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.ConditionProfile;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.StatusBenefit;
import dev.kizuna.meridian.technique.server.TechniqueStatusFiles;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import javax.imageio.ImageIO;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/** 功法框架自带的通用状态各有各的图标、文案、命中表现、伤害类型，不借别的状态的。 */
public final class TechniqueStatusAssetsTest {
    private static final String STATUSES = "/data/meridian_technique/statuses.txtpb";
    private static final String ICONS = "/assets/meridian_technique/textures/mob_effect/";
    private static final String SPRITES = "/assets/meridian_technique/textures/particle/";
    private static final List<String> OWN_SPRITES = List.of("daze_stars_0", "daze_stars_1", "daze_stars_2",
            "daze_stars_3", "winded_breath_0", "winded_breath_1", "winded_breath_2");
    private static final int ALPHA_SHIFT = 24;
    private static final List<String> LANGS = List.of("zh_cn", "en_us");

    @Test
    public void everyStatusHasItsOwnNameDescriptionAndIcon() throws IOException {
        // 名字、描述两种语言都写了，描述不和名字或别的状态的描述重复；图标文件各不相同。
        List<StatusBenefit> statuses = statuses();
        for (String lang : LANGS) {
            JsonObject strings = lang(lang);
            Set<String> descriptions = new HashSet<>();
            for (StatusBenefit status : statuses) {
                String key = "effect." + status.getId().replace(':', '.');
                assertTrue(lang + " 缺名字 " + key, strings.has(key));
                assertTrue(lang + " 缺描述 " + key, strings.has(key + ".description"));
                String description = strings.get(key + ".description").getAsString();
                assertFalse(lang + " 描述照抄了名字 " + key, description.equals(strings.get(key).getAsString()));
                assertTrue(lang + " 描述和别的状态重复 " + key, descriptions.add(description));
            }
        }
        Set<String> icons = new HashSet<>();
        for (StatusBenefit status : statuses) {
            byte[] icon = bytes(ICONS + path(status) + ".png");
            assertTrue("图标借了别的状态的 " + status.getId(), icons.add(Arrays.toString(icon)));
        }
    }

    @Test
    public void harmfulStatusesPickTheirOwnParticleSoundAndDamageType() throws IOException {
        // 有害状态的命中粒子、命中声音、持续伤害类型各状态互不相同。
        Set<String> particles = new HashSet<>();
        Set<String> sounds = new HashSet<>();
        Set<String> damageTypes = new HashSet<>();
        for (StatusBenefit status : statuses()) {
            ConditionProfile condition = status.getCondition();
            if (!condition.getHarmful()) {
                continue;
            }
            var presentation = condition.getPresentation();
            assertTrue("命中粒子借了别的状态的 " + status.getId(), particles.add(presentation.getParticleId()));
            assertTrue("命中声音借了别的状态的 " + status.getId(), sounds.add(presentation.getSound().getSoundId()));
            if (condition.hasDamageOverTime()) {
                String type = condition.getDamageOverTime().getDamageTypeId();
                assertTrue("伤害类型借了别的状态的 " + status.getId(), damageTypes.add(type));
            }
        }
        assertEquals("每个通用状态都应有命中表现", statuses().size(), particles.size());
    }

    @Test
    public void ownParticleSpritesHaveTransparentCorners() throws IOException {
        // 自己画的粒子贴图四角必须全透明；底色填实了，游戏里会是一块方片。
        for (String sprite : OWN_SPRITES) {
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(bytes(SPRITES + sprite + ".png")));
            int right = image.getWidth() - 1;
            int bottom = image.getHeight() - 1;
            int corners = image.getRGB(0, 0) | image.getRGB(right, 0) | image.getRGB(0, bottom)
                    | image.getRGB(right, bottom);
            assertEquals("粒子贴图底色不透明 " + sprite, 0, corners >>> ALPHA_SHIFT);
        }
    }

    private static List<StatusBenefit> statuses() throws IOException {
        // 读模组里随附的状态文件，走和启动时同一个解析校验。
        String text = new String(bytes(STATUSES), StandardCharsets.UTF_8);
        return TechniqueStatusFiles.parseText(STATUSES, text).getStatusesList();
    }

    private static JsonObject lang(String lang) throws IOException {
        // 读模组语言文件。
        String text = new String(bytes("/assets/meridian_technique/lang/" + lang + ".json"), StandardCharsets.UTF_8);
        return JsonParser.parseString(text).getAsJsonObject();
    }

    private static String path(StatusBenefit status) {
        // 状态 ID 的路径部分，也是图标文件名。
        return status.getId().substring(status.getId().indexOf(':') + 1);
    }

    private static byte[] bytes(String resource) throws IOException {
        // 从测试类路径读资源，缺了直接失败。
        try (InputStream stream = TechniqueStatusAssetsTest.class.getResourceAsStream(resource)) {
            assertNotNull("缺资源 " + resource, stream);
            return stream.readAllBytes();
        }
    }
}
