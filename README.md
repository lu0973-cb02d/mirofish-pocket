# MiroFish Pocket

Android 手机直连兼容 OpenAI Chat Completions 的模型服务。手机负责组织请求、保留本次上下文、展示推演和采访结果。模型在所选服务商运行，需要联网，使用服务可能收费。

独立项目，包名 `io.mirofish.pocket`。无需安装 MiroFish 服务器、Python 或 Zep。需要自托管、持久化项目、独立工作区或 OASIS 推演时，请看另一个项目 [MiroFish Server App](https://github.com/lu0973-cb02d/mirofish-server-app)。

[Android 构建与测试](https://github.com/lu0973-cb02d/mirofish-pocket/actions/workflows/android.yml) · [反馈问题](https://github.com/lu0973-cb02d/mirofish-pocket/issues)

## 开始推演

1. 从上方构建页面选择成功的 main 运行，在 Artifacts 下载并解压调试包（需登录 GitHub），或按下方步骤自行构建。安装后填写可信的 HTTPS 模型地址、模型 ID 和 API Key。地址支持域名、以 /v1 结尾的地址或完整的 /chat/completions 路径。
2. 粘贴文字资料并选择 1、3 或 5 轮互动，核对目标地址和最多调用次数。
3. 第一次调用提取角色和关系，随后每轮调用一次模型模拟多个角色，最后生成总结。追问或采访每次再调用一次。
4. 点击清空会话或关闭页面结束。切换地址时需重新输入密钥。请勿将真实密钥、个人资料或推演内容附到公开 Issue 中。

密钥只用于本次 HTTPS 请求，不写入应用本地存储。资料、历史对话和问题会发给模型服务商。当前没有文件解析、持久化图数据库、独立智能体运行环境或后台任务。切换到后台后系统可能终止会话。推演是模型根据输入生成的假设，不代表真实预测。

应用内折叠的离线演示仅计算输入分数与角色关系，单独保留最近一次演示输入。不会在模型出错时自动切换到演示。

## 构建

使用 Node 22、JDK 17 或 21、Android SDK 36。最低 Android 8，需要支持现代 JavaScript 的系统 WebView。

~~~sh
npm test
./gradlew assembleDebug lintDebug
~~~

调试包位于 build/outputs/apk/debug/。正式发布需要独立签名。模型调用桥接仅在 Android 可用。单元测试使用模拟调用，不消耗 API 额度。

## 许可

本项目采用 [MIT](LICENSE)。Gradle Wrapper 保留其原有许可声明。
