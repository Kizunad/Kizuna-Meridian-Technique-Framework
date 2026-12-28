package dev.kizuna.meridian.technique.server;

import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.RefusalText;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueSlot;
import dev.kizuna.meridian.technique.server.TechniqueScrollText.Line;

import java.util.List;

/** 经脉走不通时给玩家的说明：只说这一式自己要用到的那几处哪里没通，写成可翻译的句子，不报条数。 */
public final class TechniqueMeridianText {
    /** 经脉名的语言键前缀，后接身体模板里的经脉 ID；缺键时显示模板里的名字。 */
    public static final String NAME = "meridian_name.";
    private static final int LISTED_NAMES = 4;

    /** 一条经脉的身份与模板显示名。 */
    public record Channel(String id, String name) { }

    private TechniqueMeridianText() {
        // 只做文字投影，不判断能不能施放。
    }

    public static Line closed(TechniqueSlot slot, List<Channel> open, List<Channel> closed) {
        // 指定了哪几条的（全都要用，或没有统称可说）点名没通的；要某一类里任意几条的，说这一类通到哪儿了。
        boolean everyOne = open.size() + closed.size() <= slot.getMinimumCount();
        if (everyOne || slot.getTagsCount() != 1) {
            return Line.of("refusal.meridian.named", "这一式要用到的%s还没通", names(closed));
        }
        Line group = new Line("meridian_tag." + slot.getTags(0).replace(':', '.').replace('/', '.'), "经脉", List.of());
        if (open.isEmpty()) {
            return Line.of("refusal.meridian.closed", "这一式要用到%s，你的%s都还没通", group, group);
        }
        return Line.of("refusal.meridian.partial", "这一式要用到%s，你眼下只通了%s，其余的还没通", group, names(open));
    }

    public static Line severed(List<Channel> severed) {
        // 断了的一律点名。
        return Line.of("refusal.meridian.severed", "%s已断，这一式用不了", names(severed));
    }

    private static Line names(List<Channel> channels) {
        // 动作栏只有一行：最多点四条，再多写「等」。
        Line listed = name(channels.getFirst());
        for (Channel channel : channels.stream().limit(LISTED_NAMES).skip(1).toList()) {
            listed = Line.of("refusal.meridian.and", "%s、%s", listed, name(channel));
        }
        if (channels.size() > LISTED_NAMES) {
            return Line.of("refusal.meridian.more", "%s等", listed);
        }
        return listed;
    }

    private static Line name(Channel channel) {
        // 模板显示名当中文回落；百分号按格式串转义。
        String shown = TechniqueScrollText.safeName(channel.name(), "某处").replace("%", "%%");
        return new Line(NAME + channel.id().replace(':', '.').replace('/', '.'), shown, List.of());
    }

    static RefusalText message(Line line) {
        // 回执里带语言键、中文回落和嵌套参数，由客户端按自己的语言拼句。
        var message = RefusalText.newBuilder().setKey(line.key()).setFallback(line.zh());
        for (Object argument : line.args()) {
            message.addArguments(message((Line) argument));
        }
        return message.build();
    }
}
