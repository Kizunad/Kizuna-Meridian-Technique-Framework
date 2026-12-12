package dev.kizuna.meridian.technique.fabric.client;

import org.tomlj.Toml;
import org.tomlj.TomlParseResult;
import java.util.LinkedHashMap;
import java.util.Map;

/** 本机的打击反馈开关，读 config/meridian-technique-feel.toml。
 * 文件不在就写一份默认的，只影响自己看到的画面。
 */
public record TechniqueFeelSettings(boolean hitParticles, boolean blood, boolean cameraShake, boolean viewPunch,
                                    boolean slowMotion, boolean flash) {
    private static final String FILE = TechniqueFeelFile.NAME;
    static final String DEFAULTS = """
            # 打击反馈（只影响你自己的画面，改完重进世界生效）

            # 打中时要不要出粒子。
            hit_particles = true

            # 打中有血肉的目标时出不出血。关掉以后换成普通的冲击粒子。
            blood = true

            # 自己出招打中时镜头要不要震一下（挨打和旁观不震）。
            camera_shake = true

            # 重击命中时视角要不要瞬间收窄再弹回。
            view_punch = true

            # 破架一类的时刻要不要短暂放慢画面。
            slow_motion = true

            # 命中时要不要闪光。
            flash = true

            # 输入缓冲（毫秒，服务端读；单机就是这份文件）。
            # 招式按早了一点，替你记这么久，到能出手时自己放出来。0 是关掉。
            input_buffer_millis = 400

            # 辅助瞄准：一击按原规则没打到人时，把准星附近的一个人吸过来。进世界时发给服务端。
            aim_assist = true

            # 眩晕时视角要不要轻轻晃。关掉只是不晃，眩晕别的后果照旧。
            daze_sway = true
            """;

    public static TechniqueFeelSettings load() {
        return parse(TechniqueFeelFile.read(DEFAULTS));
    }

    public static TechniqueFeelSettings parse(String text) {
        // 缺的键用默认值；写错类型直接报错，不悄悄当成默认。
        TomlParseResult toml = Toml.parse(text);
        if (toml.hasErrors()) {
            throw new IllegalArgumentException(FILE + " 写错了：" + toml.errors().getFirst());
        }
        return new TechniqueFeelSettings(enabled(toml, "hit_particles"), enabled(toml, "blood"),
                enabled(toml, "camera_shake"), enabled(toml, "view_punch"), enabled(toml, "slow_motion"),
                enabled(toml, "flash"));
    }

    private static boolean enabled(TomlParseResult toml, String key) {
        // 没写这一项按开着算。
        Boolean value = toml.getBoolean(key);
        return value == null || value;
    }

    public static void save(TechniqueFeelSettings settings) {
        // 只改这六个客户端开关所在的行：服务端读的输入缓冲、辅助瞄准放宽数值、辅助瞄准偏好和注释原样留着。
        // 原来整份重写，单机里每保存一次就把服务端那几项冲回默认。
        TechniqueFeelFile.write(values(settings), DEFAULTS);
    }

    static Map<String, String> values(TechniqueFeelSettings settings) {
        // 稳定键序：文件里缺这些键时按这个顺序接在末尾。
        Map<String, String> values = new LinkedHashMap<>();
        values.put("hit_particles", Boolean.toString(settings.hitParticles()));
        values.put("blood", Boolean.toString(settings.blood()));
        values.put("camera_shake", Boolean.toString(settings.cameraShake()));
        values.put("view_punch", Boolean.toString(settings.viewPunch()));
        values.put("slow_motion", Boolean.toString(settings.slowMotion()));
        values.put("flash", Boolean.toString(settings.flash()));
        return values;
    }
}
