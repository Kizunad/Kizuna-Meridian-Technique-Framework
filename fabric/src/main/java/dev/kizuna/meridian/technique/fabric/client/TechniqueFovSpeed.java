package dev.kizuna.meridian.technique.fabric.client;

import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;

/**
 * 视野缩放用的移速：去掉 Meridian 各模组自己加的移速修正，只留原版和其他模组的。
 *
 * <p>原版按移速属性缩放视野，功法定身、练功、点穴等把移速压到 0 时视野会猛缩、结束时弹回。
 * 修正身份的命名空间是 {@code meridian} 或以 {@code meridian_} 开头的都不参与视野；
 * 原版疾跑、药水的修正身份在 {@code minecraft} 下，照常缩放。</p>
 */
public final class TechniqueFovSpeed {
    private static final String NAMESPACE = "meridian";
    private static final String NAMESPACE_PREFIX = NAMESPACE + "_";

    private TechniqueFovSpeed() {
        // 只有静态换算入口。
    }

    public static double value(AttributeInstance speed, double vanilla) {
        // 没有自家修正时直接用原版已算好的值，画面与原版逐像素一致；有才按原版公式去掉它们重算。
        if (speed == null || speed.getModifiers().stream().noneMatch(TechniqueFovSpeed::ours)) {
            return vanilla;
        }
        double added = speed.getBaseValue();
        for (AttributeModifier modifier : kept(speed, AttributeModifier.Operation.ADD_VALUE)) {
            added += modifier.amount();
        }
        double scaled = added;
        for (AttributeModifier modifier : kept(speed, AttributeModifier.Operation.ADD_MULTIPLIED_BASE)) {
            scaled += added * modifier.amount();
        }
        for (AttributeModifier modifier : kept(speed, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL)) {
            scaled *= 1 + modifier.amount();
        }
        return speed.getAttribute().value().sanitizeValue(scaled);
    }

    public static boolean ours(AttributeModifier modifier) {
        // 按修正身份的命名空间认自家：Meridian 全家都用 meridian 或 meridian_ 开头的命名空间。
        Identifier id = modifier.id();
        String namespace = id.getNamespace();
        return namespace.equals(NAMESPACE) || namespace.startsWith(NAMESPACE_PREFIX);
    }

    private static Iterable<AttributeModifier> kept(AttributeInstance speed, AttributeModifier.Operation operation) {
        // 取某一种运算下不属于自家的修正，顺序与原版重算无关（同种运算可交换）。
        return speed.getModifiers().stream()
                .filter(modifier -> modifier.operation() == operation)
                .filter(modifier -> !ours(modifier))
                .toList();
    }
}
