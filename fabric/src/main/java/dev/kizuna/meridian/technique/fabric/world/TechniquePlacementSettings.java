package dev.kizuna.meridian.technique.fabric.world;

import dev.kizuna.meridian.technique.server.TechniquePlacements.Thresholds;
import net.fabricmc.loader.api.FabricLoader;
import org.tomlj.Toml;
import org.tomlj.TomlParseResult;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 落点的服务端数值，在 config/meridian-technique-placement.toml：低头、抬头换组的门槛，
 * 和「目标躯干中心」在身高上的位置。文件或键不在时用默认值。
 */
record TechniquePlacementSettings(Thresholds thresholds, double torsoHeightRatio) {
    private static final String FILE = "meridian-technique-placement.toml";
    /** 人形躯干中心大约在身高六成处（胸口），蹲下、骑乘时碰撞箱变了它跟着变。 */
    static final double DEFAULT_TORSO_HEIGHT_RATIO = 0.6;
    static final TechniquePlacementSettings DEFAULT =
            new TechniquePlacementSettings(Thresholds.DEFAULT, DEFAULT_TORSO_HEIGHT_RATIO);

    TechniquePlacementSettings {
        // 躯干中心必须在碰撞箱里面。
        if (!(torsoHeightRatio > 0 && torsoHeightRatio < 1)) {
            throw new IllegalArgumentException(FILE + " 的 torso_height_ratio 要在 0 到 1 之间（不含两端）："
                    + torsoHeightRatio);
        }
    }

    static TechniquePlacementSettings load() {
        // 没有文件就全用默认值。
        Path path = FabricLoader.getInstance().getConfigDir().resolve(FILE);
        if (Files.notExists(path)) {
            return DEFAULT;
        }
        try {
            return parse(Files.readString(path));
        } catch (IOException failure) {
            throw new UncheckedIOException("读不了落点配置 " + path, failure);
        }
    }

    static TechniquePlacementSettings parse(String text) {
        // 缺键用默认值；写错类型或越界直接报错，不悄悄当成默认。
        TomlParseResult toml = Toml.parse(text);
        if (toml.hasErrors()) {
            throw new IllegalArgumentException(FILE + " 写错了：" + toml.errors().getFirst());
        }
        double low = number(toml, "low_degrees", Thresholds.DEFAULT.lowDegrees());
        double high = number(toml, "high_degrees", Thresholds.DEFAULT.highDegrees());
        double torso = number(toml, "torso_height_ratio", DEFAULT_TORSO_HEIGHT_RATIO);
        return new TechniquePlacementSettings(new Thresholds(low, high), torso);
    }

    private static double number(TomlParseResult toml, String key, double fallback) {
        // 整数和小数都收（写 20 和 20.0 一样）；别的类型报错。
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
