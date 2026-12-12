package dev.kizuna.meridian.technique.fabric.world;

import dev.kizuna.meridian.technique.server.TechniqueTimings.StaggerScale;
import net.fabricmc.loader.api.FabricLoader;
import org.tomlj.Toml;
import org.tomlj.TomlParseResult;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 时机的服务端数值，在 config/meridian-technique-timing.toml：硬直随双方身体缩放的上下限，
 * 和硬直时的移动倍率。文件或键不在时用默认值。
 */
record TechniqueTimingSettings(StaggerScale scale, double movementMultiplier) {
    private static final String FILE = "meridian-technique-timing.toml";
    /** 和伤害附属受击僵直的默认移动倍率一致。 */
    static final double DEFAULT_MOVEMENT_MULTIPLIER = 0.5;
    static final TechniqueTimingSettings DEFAULT =
            new TechniqueTimingSettings(StaggerScale.DEFAULT, DEFAULT_MOVEMENT_MULTIPLIER);

    TechniqueTimingSettings {
        // 受击硬直只减速不定身，0 会被僵直入口拒绝。
        if (!(movementMultiplier > 0 && movementMultiplier <= 1)) {
            throw new IllegalArgumentException(FILE + " 的 movement_multiplier 要大于 0、不超过 1："
                    + movementMultiplier);
        }
    }

    static TechniqueTimingSettings load() {
        // 没有文件就全用默认值。
        Path path = FabricLoader.getInstance().getConfigDir().resolve(FILE);
        if (Files.notExists(path)) {
            return DEFAULT;
        }
        try {
            return parse(Files.readString(path));
        } catch (IOException failure) {
            throw new UncheckedIOException("读不了时机配置 " + path, failure);
        }
    }

    static TechniqueTimingSettings parse(String text) {
        // 缺键用默认值；写错类型或越界直接报错，不悄悄当成默认。
        TomlParseResult toml = Toml.parse(text);
        if (toml.hasErrors()) {
            throw new IllegalArgumentException(FILE + " 写错了：" + toml.errors().getFirst());
        }
        StaggerScale fallback = StaggerScale.DEFAULT;
        var scale = new StaggerScale(number(toml, "min_capability", fallback.minimumCapability()),
                number(toml, "min_stagger_ratio", fallback.minimumRatio()),
                number(toml, "max_stagger_ratio", fallback.maximumRatio()));
        return new TechniqueTimingSettings(scale,
                number(toml, "movement_multiplier", DEFAULT_MOVEMENT_MULTIPLIER));
    }

    private static double number(TomlParseResult toml, String key, double fallback) {
        // 整数和小数都收；别的类型报错。
        Object value = toml.get(key);
        if (value == null) {
            return fallback;
        }
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        throw new IllegalArgumentException(FILE + " 的 " + key + " 要写数字：" + value);
    }
}
