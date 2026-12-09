package dev.kizuna.meridian.technique.fabric;

import dev.kizuna.meridian.technique.fabric.world.TechniqueStatusBenefits;
import dev.kizuna.meridian.technique.server.TechniqueCatalogManifest;
import dev.kizuna.meridian.technique.server.TechniqueStatusFiles;
import java.util.Comparator;
import java.util.List;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;

/** 从各模组 fabric.mod.json 的 {@code meridian_technique:statuses} 读状态文件，模组初始化时登记成原版效果。 */
public final class TechniqueStatusDiscovery {
    private TechniqueStatusDiscovery() {
        // 只在初始化时跑一次，不保存状态。
    }

    public static void register() {
        // 按模组 ID 排序，两端登记顺序一致；只认模组内的 .txtpb 相对路径。
        List<ModContainer> mods = FabricLoader.getInstance().getAllMods().stream()
                .sorted(Comparator.comparing(mod -> mod.getMetadata().getId()))
                .toList();
        for (ModContainer mod : mods) {
            for (String path : TechniqueCatalogDiscovery.customPaths(mod, TechniqueStatusFiles.CUSTOM_KEY)) {
                String source = mod.getMetadata().getId() + ":" + path;
                if (!path.endsWith(TechniqueCatalogManifest.TEXT_SUFFIX)) {
                    throw new IllegalArgumentException(source + "：状态文件必须是 .txtpb");
                }
                var registry = TechniqueStatusFiles.read(source, TechniqueCatalogDiscovery.resource(mod, path));
                TechniqueStatusBenefits.registerData(source, registry.getStatusesList());
            }
        }
    }
}
