package dev.kizuna.meridian.technique.fabric;

import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.RefusalText;
import dev.kizuna.meridian.technique.server.TechniqueService;
import net.minecraft.network.chat.Component;

/** 把回执里的可翻译说明变成聊天组件，客户端按自己的语言显示。 */
public final class TechniqueRefusals {
    private TechniqueRefusals() {
        // 纯展示转换。
    }

    static Component component(TechniqueService.LearningDeniedException denied) {
        // 学不成时说清哪里没通；境界一类的原因照旧。
        return denied.refusal().map(TechniqueRefusals::component)
                .orElseGet(() -> Component.literal(denied.getMessage()));
    }

    public static Component component(RefusalText text) {
        // 有译文用译文，缺键时按中文回落拼句。
        Object[] arguments = text.getArgumentsList().stream().map(TechniqueRefusals::component).toArray();
        return Component.translatableWithFallback(text.getKey(), text.getFallback(), arguments);
    }
}
