package dev.kizuna.meridian.technique.server;

import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Guard;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueReference;

import java.util.Objects;

/**
 * 当前守状态的只读投影；不持久化，也不接受客户端上传。
 *
 * <p>bodyScale 是这次施放起手冻结的身体加成（守式还手按它缩放），heldMillis 是成架到现在的身体时间
 * （瞬格看它在不在窗口里）。</p>
 */
public record GuardState(String bodyId, String castId, TechniqueReference technique, Guard guard,
                         double bodyScale, long heldMillis) {
    /** 不知道成架多久时当作早已成架，任何瞬格窗口都不成立。 */
    public static final long HELD_UNKNOWN = Long.MAX_VALUE;

    public GuardState {
        // 查询结果保留精确身体与施放身份，供受击结算后定向收势。
        Objects.requireNonNull(bodyId);
        TechniqueValues.castId(castId);
        Objects.requireNonNull(technique);
        Objects.requireNonNull(guard);
        if (!Double.isFinite(bodyScale) || bodyScale <= 0 || heldMillis < 0) {
            throw new IllegalArgumentException("守状态的身体加成须为正、成架时长不能为负");
        }
    }

    /** 旧的四项写法：身体加成按 1、成架时长未知。 */
    public GuardState(String bodyId, String castId, TechniqueReference technique, Guard guard) {
        // 没跟着改的下游照旧构造：不缩放，也永远不会被判成瞬格。
        this(bodyId, castId, technique, guard, 1, HELD_UNKNOWN);
    }
}
