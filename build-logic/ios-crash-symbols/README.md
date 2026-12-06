# iOS 崩溃源码行号

真机构建时，Xcode 从本次构建的 dSYM 读取 Compose 源码行号。App 保留异常的原始堆栈，在匹配的帧下面追加一行，例如 `↳ MobileHomePage.kt:192`。

生成器只收录仓库内 `src/<源集>/kotlin` 下含 `@Composable` 的文件。同一文件里的 effect、点击回调等也随文件一起收录。生成器合并 dSYM 中相邻且位置相同的区间，再按起始地址分块，把块内偏移、区间长度、文件编号和行号分列存储并用 zlib 压缩。App 解压后按块索引和列直接查询。

行号表与 Android 共用 [体积预算配置](../crash-lines-budget.json)。压缩资源上限为 1 MiB。超限时依次尝试保留 course、login、home、schedule，再处理包括 affair 在内的普通模块。子模块继承所属模块的优先级。

App 用镜像 UUID 校验行号表，按本次进程的加载地址查询。运行时只展示编译器实际记录的位置，行号为零或区间无匹配时保留原始帧。Release 优化或编译器生成的代码有时只对应 lambda 的开头或文件第 1 行。

生成器测试可运行 `python3 -B -m unittest discover -s build-logic/ios-crash-symbols`。验证运行时显示时，在真机上从已收录的 Compose 文件触发一次测试异常，核对弹窗里的文件名和行号。对于保存到下次启动的报告，可以用同一构建的 dSYM、报告里的镜像加载地址和栈帧地址，通过 `atos -arch arm64 -o <DWARF文件> -l <加载地址> <栈帧地址>` 交叉核对。
