# MiroFish Pocket

**把一段资料变成多轮角色推演，在 Android 上直接向模型追问。**

[下载 Android v0.2.0](https://github.com/lu0973-cb02d/mirofish-pocket/releases/download/v0.2.0/MiroFishPocket-0.2.0.apk) · [发行说明和校验值](https://github.com/lu0973-cb02d/mirofish-pocket/releases/tag/v0.2.0) · [构建状态](https://github.com/lu0973-cb02d/mirofish-pocket/actions/workflows/android.yml) · [反馈问题](https://github.com/lu0973-cb02d/mirofish-pocket/issues)

手机直接连接你选择的模型服务，无需自建 MiroFish 服务器、安装 Python 或配置 Zep。模型推演需要联网和自己的 API Key，服务商可能收费。

<img src="docs/pocket.png" width="285" alt="手机界面预览，包含模型设置、夜间公交示例和轮数选择">

## 试一次夜间公交听证会

1. 在 Android 8.0 或更新版本上安装 APK，保持系统 WebView 更新。若装过同包名的调试版，先保存所需内容，再卸载调试版。卸载会清除本地数据。
2. 填写兼容 OpenAI Chat Completions 的 HTTPS 服务地址、模型 ID 和 API Key。地址可用域名、以 `/v1` 结尾的地址或完整的 `/chat/completions` 路径。模型需要支持非流式文本回复和 `max_tokens` 参数。
3. 保留示例资料，先选 1 轮。点「生成角色并推演」，核对服务地址和调用次数后确认。
4. 阅读模型提取的角色和关系、各方行动及总结报告。再试着问「请运营方说明，如果夜间上座率只有两成，会如何调整路线？」。

| 选择 | 角色与关系 | 互动 | 总结 | 合计请求 |
| --- | ---: | ---: | ---: | ---: |
| 1 轮 | 1 | 1 | 1 | 3 |
| 3 轮 | 1 | 3 | 1 | 5 |
| 5 轮 | 1 | 5 | 1 | 7 |

每次追问另发 1 次请求。后续请求会携带已有对话，轮数越多，输入量通常越大。「当前请求后停止」会阻止后续轮次，已发出的请求仍可能计费。

## 数据和能力边界

- API Key 用于本次 HTTPS 请求，不写入应用本地存储。资料和对话将发送给所选服务商，请核对域名并使用脱敏材料。
- 输入支持最多 10,000 个字符。模型会话仅在当前页面保留，清空或重载页面后不能恢复。切到后台也可能被系统回收。
- 由一个模型在同一上下文中模拟多个角色，关系以文字呈现。结果适合探索假设，不能作为真实预测。
- 折叠的离线规则演示仅计算分数，会保存最近一次演示输入。模型请求失败时不会自动切换到它。
- 需要文档上传、持久化图谱、OASIS 推演、后台任务和团队工作区时，请看独立维护的 [MiroFish Server App](https://github.com/lu0973-cb02d/mirofish-server-app)。

## 常见问题

- **HTTP 401 或 403**　核对密钥、服务地址和模型访问权限。不要在 Issue 中粘贴密钥。
- **HTTP 404**　核对服务商的完整 Chat Completions 路径，尤其是自定义前缀。
- **HTTP 429**　检查额度和请求频率，等待后减少互动轮数再试。
- **没有返回文本**　请确认服务返回非流式的 `choices[0].message.content` 文本。

## 校验与构建

包名为 `io.mirofish.pocket`。正式版签名证书的 SHA-256 指纹如下，文件校验值另见每次发行的 SHA256SUMS.txt。

```text
b7e252626f8b96a05690a46db63b91e1e4c398bcac6589137978c76e8e8034dd
```

开发环境使用 JDK 17、Node.js 22 和 Android SDK 36。设置 ANDROID_HOME 后运行以下命令。

```sh
git clone https://github.com/lu0973-cb02d/mirofish-pocket.git
cd mirofish-pocket
npm test
./gradlew assembleDebug lintDebug
```

单元测试使用模拟调用，不消耗 API 额度。调试包位于 `build/outputs/apk/debug/`。运行 `./gradlew assembleRelease` 生成未签名发行包，自行分发时请使用自己的签名。项目使用 [MIT 许可证](LICENSE)，Gradle Wrapper 保留其原有许可声明。
