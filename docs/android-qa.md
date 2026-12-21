# Android 独立版回归检查

使用专用 Android 虚拟设备和合成资料。测试前记录 Android API、WebView 版本及 APK 的 SHA-256。覆盖升级需要两个使用相同签名且版本号递增的 APK。

```sh
adb install -r previous.apk
adb shell am start -W -n io.mirofish.pocket/.Pocket
# 验证旧版后覆盖安装
adb install -r candidate.apk
adb shell am start -W -n io.mirofish.pocket/.Pocket
adb shell dumpsys package io.mirofish.pocket | grep versionName
```

## 正常流程

1. 填写可信的 HTTPS Chat Completions 服务、模型 ID 和测试密钥。先取消确认，检查接口收到零次请求。
2. 用默认夜间公交资料进行三轮推演。检查角色、三轮互动和总结依序出现，接口应收到 5 次请求，messages 数依次为 2、4、6、8、10。
3. 生成期间旋转屏幕，按 Home 再从最近任务返回。确认进度和内容保留，没有重复调用。进程被系统回收后会话会结束。
4. 追问一条，检查第 6 次请求带上前面的报告。修改服务地址，确认密钥已清空。

## 故障与恢复

使用可控制响应的测试服务。只对专用虚拟设备配置测试证书，保持客户端 TLS 验证开启。

- 首次调用分别返回 HTTP 401、429、200 加空对象和延迟超过 120 秒的响应。检查错误提示、旧报告及重试按钮。恢复正常响应后重新推演。
- 在慢请求期间点击停止。当前请求结束后应停止，检查服务没有收到后续请求。
- 清空资料尝试重新推演。旧报告应保留，服务不应收到请求。
- 清空会话后确认密钥和报告已消失。检查 `adb logcat -b crash -d` 和 `adb shell dumpsys activity exit-info io.mirofish.pocket`，区分安装更新导致的退出和异常退出。

截图避开密钥和私有资料。分别记录真实模型与模拟响应的结果，单个虚拟设备不能覆盖其他系统版本和厂商后台策略。
