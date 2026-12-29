# Xray 核心（gomobile 绑定）不可混淆改名
-keep class go.** { *; }
-keep class libv2ray.** { *; }
# Gson 反射序列化的数据模型
-keep class top.fuxicun.xiaozhou.speedtest.Node { *; }
-keep class top.fuxicun.xiaozhou.speedtest.HistoryRecord { *; }
-keep class top.fuxicun.xiaozhou.speedtest.Subscription { *; }
-keep class top.fuxicun.xiaozhou.speedtest.AppSettings { *; }
-keep class top.fuxicun.xiaozhou.speedtest.FragmentSpec { *; }
# SnakeYAML
-keep class org.yaml.snakeyaml.** { *; }
-dontwarn org.yaml.snakeyaml.**
