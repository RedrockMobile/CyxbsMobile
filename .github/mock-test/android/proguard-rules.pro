# 宿主机以完整类名和方法名选择测试，JUnit 通过反射读取用例、规则和生命周期方法。
-keep class com.cyxbs.ci.mock.AppFlowTest { *; }

# 系统通过 SDK 桩中不可见的入口分发跳转，裁掉它会让 IntentMonitor 收不到点击更新的请求。
-keepclassmembers class androidx.test.runner.MonitoringInstrumentation {
    *** execStartActivity(...);
}
