package com.cyxbs.components.base.crash

/** iOS、桌面和 Web 构建没有 Android R8 行号表。 */
internal actual fun resolveAndroidCrashLine(mapId: String, owner: String, method: String, line: Int): String? = null
