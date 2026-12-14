package dev.kizuna.meridian.technique.server;

import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.BrewUseMethod;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.ModuleKind;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.QiCost;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.QiCostMatching;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.QiDistribution;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueDefinition;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

/** 阅读文字只投影目录，不执行绑定或推测玩家当前支付能力。 */
public final class TechniqueScrollText {
    private static final long MILLIS_PER_SECOND = 1000;

    private TechniqueScrollText() {
        // 纯展示计算供界面与两端测试复用。
    }

    public static String key(String prefix, String id) {
        // 语言键采用 Minecraft 通用命名规则，保留目录身份的命名空间。
        return prefix + "." + id.replace(':', '.').replace('/', '.');
    }

    public static String name(String key, String fallback, Function<String, String> translate) {
        // 语言条目优先，其次目录显示名；缺失或错误条目都不能泄漏原始 ID。
        String translated = translate.apply(key);
        if (translated != null && !translated.equals(key) && !translated.isBlank() && !translated.contains(":")) {
            return translated;
        }
        return safeName(fallback, "未命名");
    }

    public static String safeName(String candidate, String fallback) {
        // 缺少显示数据时保留可读占位，不把 ns:id 当作可显示名称。
        if (candidate == null || candidate.isBlank() || candidate.contains(":")) {
            return fallback;
        }
        return candidate;
    }

    /**
     * 可翻译的一段文字：客户端按 {@code key} 查语言，缺键时用 {@code zh} 做格式回落；
     * {@code key} 为空表示把参数用 {@code zh} 原样连接（例如费用之间的「 + 」）。
     * 参数是字符串（数字等原样显示）或嵌套的 {@link Line}。中文文字与改成可翻译之前逐字相同。
     */
    public record Line(String key, String zh, List<Object> args) {
        public Line {
            args = List.copyOf(args);
        }

        static Line of(String key, String zh, Object... args) {
            return new Line(PREFIX + key, zh, List.of(args));
        }

        static Line joined(String separator, List<Line> parts) {
            return new Line(null, separator, List.copyOf(parts));
        }

        public boolean joined() {
            return key == null;
        }

        /** 不查语言、按中文回落拼出的整行，服务端说明和旧测试仍用这一写法。 */
        public String text() {
            if (joined()) {
                var parts = new ArrayList<String>();
                for (Object arg : args) {
                    parts.add(argText(arg));
                }
                return String.join(zh, parts);
            }
            Object[] values = args.stream().map(TechniqueScrollText::argText).toArray();
            return String.format(Locale.ROOT, zh, values);
        }
    }

    /** 卷轴数值行与说明的语言键前缀；zh_cn 写的模板与下面的中文逐字一致（单测核对）。 */
    public static final String PREFIX = "text.meridian_technique.";

    private static String argText(Object arg) {
        return arg instanceof Line line ? line.text() : String.valueOf(arg);
    }

    /** 式的完整说明键：式短名键加 .description，和 display_name 的键规则一致。 */
    public static String descriptionKey(String techniqueId) {
        return key("technique", techniqueId) + ".description";
    }

    /** 语言里有说明键用译文，否则原样显示目录说明（不会显示键名或空白）。 */
    public static String description(String techniqueId, String fallback, Function<String, String> translate) {
        String key = descriptionKey(techniqueId);
        String translated = translate.apply(key);
        if (translated != null && !translated.equals(key) && !translated.isBlank()) {
            return translated;
        }
        return fallback;
    }

    public static List<String> details(TechniqueDefinition definition) {
        // 中文整行写法保持不变，供服务端说明与测试使用；界面改用 detailLines 逐段翻译。
        return detailLines(definition).stream().map(Line::text).toList();
    }

    public static List<Line> detailLines(TechniqueDefinition definition) {
        // 起手、出招、收势和冷却均按目录毫秒转换，费用保持 EACH 与 EVEN 的差异。
        var phases = definition.getPhases();
        Line costRow = Line.of("detail.cost_cooldown", "真元：%s　冷却：%s 秒",
                qiCost(definition), seconds(definition.getCooldownMillis()));
        String movementText = decimal(TechniqueMovement.multiplier(definition));
        if (TechniqueSustained.enabled(definition)) {
            // 按住才持续的式没有固定的出招时长：只写起手和收势，中间写明看按多久。
            return List.of(costRow,
                    Line.of("detail.cast_sustained", "施放：起手 %s 秒，按住多久持续多久，松手后收势 %s 秒",
                            seconds(phases.getWarmupMillis()), seconds(phases.getRecoveryMillis())),
                    Line.of("detail.handling", "手持：%s　移动：%s 倍　冲刺：%s",
                            heldText(definition), movementText, Line.of("detail.no", "否")));
        }
        long total = phases.getWarmupMillis() + phases.getActiveMillis() + phases.getRecoveryMillis();
        boolean dash = definition.getEffectsList().stream().anyMatch(effect -> effect.hasImpulse());
        Line dashText = dash ? Line.of("detail.yes", "是") : Line.of("detail.no", "否");
        return List.of(costRow,
                Line.of("detail.cast", "施放：%s 秒（起手 %s / 出招 %s / 收势 %s 秒）", seconds(total),
                        seconds(phases.getWarmupMillis()), seconds(phases.getActiveMillis()),
                        seconds(phases.getRecoveryMillis())),
                Line.of("detail.handling", "手持：%s　移动：%s 倍　冲刺：%s",
                        heldText(definition), movementText, dashText));
    }

    private static Line heldText(TechniqueDefinition definition) {
        // 用药的式写要哪种巫药，射击式写弓或弩，兵器打击和破门写需要；其余不看手里拿什么。
        if (definition.hasBrewItem()) {
            var uses = definition.getBrewItem().getPhysicalUsesList();
            if (uses.size() == 1 && uses.get(0) == BrewUseMethod.DRINK) {
                return Line.of("held.brew_drink", "饮用巫药");
            }
            if (uses.size() == 1 && uses.get(0) == BrewUseMethod.SPLASH) {
                return Line.of("held.brew_splash", "喷溅巫药");
            }
            return Line.of("held.brew", "巫药");
        }
        if (definition.hasProjectileWeapon()) {
            return switch (definition.getProjectileWeapon()) {
                case BOW -> Line.of("held.bow", "弓");
                case CROSSBOW -> Line.of("held.crossbow", "弩");
                case HELD_SPLASH_BREW -> Line.of("held.brew_splash", "喷溅巫药");
                default -> Line.of("held.melee", "近战兵器");
            };
        }
        boolean held = definition.getEffectsList().stream()
                .anyMatch(effect -> effect.hasWeaponStrike() || effect.hasBreakBlocks());
        return held ? Line.of("held.melee", "近战兵器") : Line.of("held.any", "不限");
    }

    public static String summary(TechniqueDefinition definition) {
        return summaryLine(definition).text();
    }

    public static Line summaryLine(TechniqueDefinition definition) {
        // 卷轴提示每式一行：最低境界和真元费用，例如「游炁，金行真元 0.3」；未声明境界时只写费用。
        var costs = new ArrayList<Line>();
        for (var cost : definition.getCost().getQiList()) {
            Object kind = Line.of("summary.qi", "真元");
            if (cost.getMatching() == QiCostMatching.ATTRIBUTE_AT_LEAST_PHASE) {
                kind = elementQi(cost.getAttribute());
            }
            costs.add(Line.of("summary.cost", "%s %s%s", kind, decimal(cost.getAmount().getValue()),
                    perMeridian(definition, cost)));
        }
        Line costText = costs.isEmpty() ? Line.of("summary.no_cost", "不耗真元") : Line.joined(" + ", costs);
        int realmValue = definition.getMinimumRealmValue();
        if (TechniqueNames.realm(realmValue).isEmpty()) {
            return costText;
        }
        return Line.of("summary.realm_cost", "%s，%s", realm(realmValue), costText);
    }

    /** 境界名：和 TechniqueNames.realm 同字，未声明时为空。 */
    public static Line realm(int realmValue) {
        return Line.of("realm." + realmValue, TechniqueNames.realm(realmValue));
    }

    /** 五行名：内置五行之外的属性写「指定属性」。 */
    public static Line element(String attributeId) {
        String zh = TechniqueNames.element(attributeId);
        String path = attributeId.startsWith("meridian:") && !zh.equals("指定属性")
                ? attributeId.substring("meridian:".length()) : "other";
        return Line.of("element." + path, zh);
    }

    public static Line elementQi(String attributeId) {
        // 五行写成「金行真元」，其他属性写成「指定属性真元」，与 TechniqueNames.elementQi 同字。
        if (element(attributeId).key().endsWith(".other")) {
            return Line.of("summary.attribute_qi", "%s真元", element(attributeId));
        }
        return Line.of("summary.element_qi", "%s行真元", element(attributeId));
    }

    private static Line qiCost(TechniqueDefinition definition) {
        // EACH 的实际总额取决于绑定数量，阅读页明确标记每脉费用而不伪造总量。
        var costs = new ArrayList<Line>();
        for (var cost : definition.getCost().getQiList()) {
            Object attribute = "";
            if (cost.getMatching() == QiCostMatching.ATTRIBUTE_AT_LEAST_PHASE) {
                // 指定属性的费用标出行名；内置五行之外的属性没有可读名称，只写「指定属性」。
                attribute = Line.of("cost.attribute", "（%s）", element(cost.getAttribute()));
            }
            costs.add(Line.of("cost.amount", "%s 真元%s%s", decimal(cost.getAmount().getValue()),
                    perMeridian(definition, cost), attribute));
        }
        if (costs.isEmpty()) {
            return Line.of("cost.zero", "0 真元");
        }
        return Line.joined(" + ", costs);
    }

    private static Object perMeridian(TechniqueDefinition definition, QiCost cost) {
        // 器官费用总由一个器官支付，只有经脉的逐条收费才标记每脉。
        boolean perChannel = cost.getDistribution() == QiDistribution.EACH && definition.getSlotsList().stream()
                .noneMatch(slot -> slot.getId().equals(cost.getSlotId()) && slot.getModule() == ModuleKind.ORGAN);
        return perChannel ? Line.of("cost.per_meridian", "/经脉") : "";
    }

    private static String seconds(long millis) {
        // 十进制换算不受系统地区的小数分隔符影响。
        return BigDecimal.valueOf(millis).divide(BigDecimal.valueOf(MILLIS_PER_SECOND))
                .stripTrailingZeros().toPlainString();
    }

    public static String decimalText(double value) {
        // 供其他说明复用同一种数字写法。
        return decimal(value);
    }

    private static String decimal(double value) {
        // 整数费用不带无意义的 .0，小数费用保留目录精度。
        return BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
    }
}
