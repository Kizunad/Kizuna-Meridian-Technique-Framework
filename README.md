# Kizuna Meridian 功法框架

纯 Java 25 的功法目录、标签绑定、施放编排、效果调度和 AI 选择，面向 Minecraft 26.2 宿主。当前完成阶段 1–4。

使用、边界、契约和验收记录统一维护于 [Wiki](docs/wiki/Home.md)。

许可：[PolyForm Noncommercial 1.0.0](LICENSE)。

## 构建与测试

不需要维护者用的 kz 脚本。装好 JDK 25，把 [Kizuna-Meridian-Mod-Framework](https://github.com/Kizunad/Kizuna-Meridian-Mod-Framework) 和本仓克隆到同一个目录，在本仓目录运行：

```sh
python3 ../Kizuna-Meridian-Mod-Framework/scripts/siblings.py
./gradlew test
```

`siblings.py` 克隆缺的兄弟仓，并编好编译时要读的别的仓 JAR。GameTest、客户端验收和提 PR 的约定见[参与开发](https://github.com/Kizunad/Kizuna-Meridian-Mod-Framework/blob/main/CONTRIBUTING.md)。
