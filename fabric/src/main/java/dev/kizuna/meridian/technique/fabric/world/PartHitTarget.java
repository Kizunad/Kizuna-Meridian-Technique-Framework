package dev.kizuna.meridian.technique.fabric.world;

import java.util.Optional;
import net.minecraft.world.damagesource.DamageSource;

/**
 * 自己带分部位碰撞箱的生物实现它：一下打过来，由它说打中的是哪一组，部位不再随机挑。
 * 普通攻击、弹丸、式的打击都先问它；式上写的落点（{@link TechniquePlacementScope}）对这种目标不起作用，打中哪儿就是哪儿。
 */
public interface PartHitTarget {
    /** 打中的瞄准组（伤害附属里按身体模板登记的组名）；不是冲着身上某处来的伤（摔、饿、中毒）返回空。 */
    Optional<String> hitGroup(DamageSource source);
}
