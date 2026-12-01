# iOS 崩溃源码行号

真机构建时，Xcode 从本次构建的 dSYM 读取 Kotlin 业务源码行号。App 保留异常的原始堆栈，在匹配的帧下面追加一行，例如 `↳ MobileHomePage.kt:192`。

生成器按仓库内的 `src/<源集>/kotlin` 路径识别项目代码。它从 dSYM 的行表提取精确地址区间，合并相邻且位置相同的记录。每个文件名只存一次，每段地址用 12 字节记录与上一段的距离、区间长度、文件编号和行号，再统一用 zlib 压缩。构建日志显示资源大小，超过 1 MB 时提示。

App 用镜像 UUID 校验行号表，按本次进程的加载地址查询。运行时只展示编译器实际记录的位置，行号为零或区间无匹配时保留原始帧。Release 优化或编译器生成的代码有时只对应 lambda 的开头或文件第 1 行。

生成器测试可运行 `python3 -B -m unittest discover -s build-logic/ios-crash-symbols`。用真机报告验证显示时，将 `test_runtime.swift` 复制为临时 `main.swift`，和 App 的 `IOSCrashSourceLines.swift` 一起用 macOS 的 `swiftc` 编译，传入同一归档的行号表和报告路径。
