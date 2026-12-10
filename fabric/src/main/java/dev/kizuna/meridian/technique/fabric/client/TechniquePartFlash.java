package dev.kizuna.meridian.technique.fabric.client;

import dev.kizuna.meridian.technique.fabric.world.TechniquePartBands;
import dev.kizuna.meridian.technique.fabric.world.TechniquePartBands.Band;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.HitFeel;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

/**
 * 部位闪：按落点结算的一击打中后，在目标落中的那一组外面用细粉描一圈框，约 0.2 秒。
 * 没有字，只让出手的人看出「这一下打在头上／躯干上／手臂上／腿上」。
 */
final class TechniquePartFlash {
    private static final class Flash {
        private final int entityId;
        private final Band band;
        private int ticksLeft;

        private Flash(int entityId, Band band, int ticksLeft) {
            this.entityId = entityId;
            this.band = band;
            this.ticksLeft = ticksLeft;
        }
    }

    /** 4 tick 约 0.2 秒。 */
    private static final int FLASH_TICKS = 4;
    /** 描边上相邻两颗粉的间距（格）。 */
    private static final double STEP = 0.12;
    private static final int OUTLINE_COLOR = 0xFFF2C8;
    private static final float DUST_SCALE = 0.45f;
    private static final double HALF = 0.5;
    private static final int CORNERS = 4;
    private static final List<Flash> ACTIVE = new ArrayList<>();
    private static final DustParticleOptions DUST = new DustParticleOptions(OUTLINE_COLOR, DUST_SCALE);

    private TechniquePartFlash() {
        // 只有当前在描的几处，随 tick 消掉。
    }

    /** 收到打中提示：带部位组的才描；同一个目标再挨一下就换成新的组。 */
    static void hit(HitFeel hit) {
        if (hit.getBlocked() || hit.getPartGroup().isEmpty()) {
            return;
        }
        TechniquePartBands.band(hit.getPartGroup()).ifPresent(band -> {
            ACTIVE.removeIf(flash -> flash.entityId == hit.getTargetEntityId());
            ACTIVE.add(new Flash(hit.getTargetEntityId(), band, FLASH_TICKS));
        });
    }

    /** 每个客户端 tick 描一遍还没消的框；目标不见了就丢掉。 */
    static void tick() {
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null) {
            ACTIVE.clear();
            return;
        }
        ACTIVE.removeIf(flash -> {
            Entity target = level.getEntity(flash.entityId);
            if (target == null || flash.ticksLeft <= 0) {
                return true;
            }
            outline(level, target, flash.band);
            flash.ticksLeft--;
            return false;
        });
    }

    private static void outline(ClientLevel level, Entity target, Band band) {
        // 上下各一圈水平框，四角各一条竖线，框跟着目标当前的位置走。
        double half = target.getBbWidth() * band.widthScale() * HALF;
        double low = target.getY() + target.getBbHeight() * band.low();
        double high = target.getY() + target.getBbHeight() * band.high();
        Vec3[] corners = corners(target.position(), half);
        for (int index = 0; index < CORNERS; index++) {
            Vec3 from = corners[index];
            Vec3 to = corners[(index + 1) % CORNERS];
            line(level, from.add(0, low, 0), to.add(0, low, 0));
            line(level, from.add(0, high, 0), to.add(0, high, 0));
            line(level, from.add(0, low, 0), from.add(0, high, 0));
        }
    }

    private static Vec3[] corners(Vec3 feet, double half) {
        // 只取水平方向的四个角，高度另加。
        return new Vec3[] {
            new Vec3(feet.x - half, 0, feet.z - half),
            new Vec3(feet.x + half, 0, feet.z - half),
            new Vec3(feet.x + half, 0, feet.z + half),
            new Vec3(feet.x - half, 0, feet.z + half),
        };
    }

    private static void line(ClientLevel level, Vec3 from, Vec3 to) {
        // 按固定间距撒静止的粉，粉自己很快淡掉。
        Vec3 span = to.subtract(from);
        int steps = Math.max(1, (int) Math.ceil(span.length() / STEP));
        for (int step = 0; step <= steps; step++) {
            Vec3 point = from.add(span.scale((double) step / steps));
            level.addParticle(DUST, point.x, point.y, point.z, 0, 0, 0);
        }
    }
}
