package dev.kizuna.meridian.technique.fabric.client;

import net.minecraft.resources.Identifier;

import java.util.function.Predicate;

/** 研习完成语的语言键和可重现选择规则。 */
final class TechniqueStudyLines {
    private TechniqueStudyLines() {
        // 纯规则不读取客户端状态。
    }

    static String key(Identifier volume, int number) {
        // 卷 ID 的命名空间与路径都成为语言键的一部分，避免不同附属相互覆盖。
        return "technique." + volume.getNamespace() + "." + volume.getPath() + ".studied." + number;
    }

    static int firstAvailable(Identifier volume, long seed, int lineCount, Predicate<String> available) {
        // 从玩家与卷共同决定的起点向后查找，专属语句缺失时自然落到通用池。
        int first = Math.floorMod(seed, lineCount) + 1;
        for (int offset = 0; offset < lineCount; offset++) {
            int number = Math.floorMod(first - 1 + offset, lineCount) + 1;
            if (available.test(key(volume, number))) {
                return number;
            }
        }
        return first;
    }
}
