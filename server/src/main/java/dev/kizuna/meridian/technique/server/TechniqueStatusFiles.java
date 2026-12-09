package dev.kizuna.meridian.technique.server;

import com.google.protobuf.TextFormat;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.StatusBenefit;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.StatusRegistry;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;

/**
 * 数据注册状态的文件格式：一份 {@code StatusRegistry} 文本 protobuf，每项是一个带 condition 的状态。
 *
 * <p>模组在 fabric.mod.json 的自定义键 {@code meridian_technique:statuses} 里列出文件，初始化时登记成原版效果；
 * 量产流水线的式卡只引用这里登记过的状态 ID。</p>
 */
public final class TechniqueStatusFiles {
    public static final String CUSTOM_KEY = "meridian_technique:statuses";
    private static final int MAX_STATUSES = 256;

    private TechniqueStatusFiles() {
        // 只解析和校验，登记由宿主做。
    }

    public static StatusRegistry read(String source, Path file) {
        // 和功法目录同一个大小上限；只认文本格式，内容是人写的。
        try {
            if (Files.size(file) > TechniqueCatalogManifest.MAX_BYTES) {
                throw TechniqueErrors.invalid(source, "状态文件超过上限");
            }
            return parseText(source, Files.readString(file, StandardCharsets.UTF_8));
        } catch (IOException exception) {
            throw new IllegalArgumentException(source + "：状态文件读取失败", exception);
        }
    }

    public static StatusRegistry parseText(String source, String text) {
        // 默认文本解析器拒绝未知字段；每项都按通用状态的契约校验，文件内 ID 不重复。
        var builder = StatusRegistry.newBuilder();
        try {
            TextFormat.getParser().merge(text, builder);
            StatusRegistry registry = builder.build();
            TechniqueValues.knownFields(registry);
            validate(registry);
            return registry;
        } catch (TextFormat.ParseException | IllegalArgumentException exception) {
            throw new IllegalArgumentException(source + "：" + exception.getMessage(), exception);
        }
    }

    private static void validate(StatusRegistry registry) {
        // 数据文件只登记通用状态；跃步、组织曲线、热兵这些仍由目录随功法声明。
        if (registry.getStatusesCount() == 0 || registry.getStatusesCount() > MAX_STATUSES) {
            throw TechniqueErrors.invalid("statuses", "状态文件要有 1–256 项");
        }
        var ids = new HashSet<String>();
        for (StatusBenefit status : registry.getStatusesList()) {
            if (!status.hasCondition()) {
                throw TechniqueErrors.invalid("statuses", "数据注册的状态只能是 condition：" + status.getId());
            }
            TechniqueBenefits.validate(status);
            if (!ids.add(status.getId())) {
                throw TechniqueErrors.invalid("statuses", "状态 ID 重复：" + status.getId());
            }
        }
    }
}
