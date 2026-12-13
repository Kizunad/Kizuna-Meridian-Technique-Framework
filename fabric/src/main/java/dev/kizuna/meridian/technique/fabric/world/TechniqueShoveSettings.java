package dev.kizuna.meridian.technique.fabric.world;

import dev.kizuna.meridian.technique.server.TechniqueShoves.Scale;
import net.fabricmc.loader.api.FabricLoader;
import org.tomlj.Toml;
import org.tomlj.TomlParseResult;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 站位的服务端数值，在 config/meridian-technique-shove.toml：位移和倒地随双方身体缩放的上下限、
 * 站姿倍率、拉近时停在多近、倒地和踉跄时的移动倍率。文件或键不在时用默认值。
 */
record TechniqueShoveSettings(Scale scale, double pullGapMeters, double movementMultiplier) {
    private static final String FILE = "meridian-technique-shove.toml";
    /** 拉近停在两人碰撞箱之间还隔这么远，免得拉进对方身体里。 */
    static final double DEFAULT_PULL_GAP_METERS = 0.4;
    /** 和时机硬直的默认移动倍率一致。 */
    static final double DEFAULT_MOVEMENT_MULTIPLIER = 0.5;
    static final TechniqueShoveSettings DEFAULT = new TechniqueShoveSettings(Scale.DEFAULT,
            DEFAULT_PULL_GAP_METERS, DEFAULT_MOVEMENT_MULTIPLIER);

    TechniqueShoveSettings {
        // 间隙不能是负的；硬直只减速不定身，0 会被僵直入口拒绝。
        if (!(pullGapMeters >= 0 && Double.isFinite(pullGapMeters))) {
            throw new IllegalArgumentException(FILE + " 的 pull_gap 要是不小于 0 的有限数：" + pullGapMeters);
        }
        if (!(movementMultiplier > 0 && movementMultiplier <= 1)) {
            throw new IllegalArgumentException(FILE + " 的 movement_multiplier 要大于 0、不超过 1："
                    + movementMultiplier);
        }
    }

    static TechniqueShoveSettings load() {
        // 没有文件就全用默认值。
        Path path = FabricLoader.getInstance().getConfigDir().resolve(FILE);
        if (Files.notExists(path)) {
            return DEFAULT;
        }
        try {
            return parse(Files.readString(path));
        } catch (IOException failure) {
            throw new UncheckedIOException("读不了站位配置 " + path, failure);
        }
    }

    static TechniqueShoveSettings parse(String text) {
        // 缺键用默认值；写错类型或越界直接报错，不悄悄当成默认。
        TomlParseResult toml = Toml.parse(text);
        if (toml.hasErrors()) {
            throw new IllegalArgumentException(FILE + " 写错了：" + toml.errors().getFirst());
        }
        Scale fallback = Scale.DEFAULT;
        var scale = new Scale(number(toml, "min_leg_capability", fallback.minimumLegCapability()),
                number(toml, "unsteady_leg_capability", fallback.unsteadyLegCapability()),
                number(toml, "crouch_multiplier", fallback.crouchMultiplier()),
                number(toml, "kicking_multiplier", fallback.kickingMultiplier()),
                number(toml, "min_build_ratio", fallback.minimumBuildRatio()),
                number(toml, "max_build_ratio", fallback.maximumBuildRatio()),
                number(toml, "min_ratio", fallback.minimumRatio()),
                number(toml, "max_ratio", fallback.maximumRatio()),
                number(toml, "stumble_ratio", fallback.stumbleRatio()));
        return new TechniqueShoveSettings(scale, number(toml, "pull_gap", DEFAULT_PULL_GAP_METERS),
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
