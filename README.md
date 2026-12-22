# MiroFish Pocket

**在 Android 本机管理资料、角色关系、推演进度和报告。**

此分支为 0.3.1 预览版。下方正式版 0.2.1 只含快速推演和规则实验。

[下载 Android v0.2.1](https://github.com/lu0973-cb02d/mirofish-pocket/releases/download/v0.2.1/MiroFishPocket-0.2.1.apk) · [发行说明和校验值](https://github.com/lu0973-cb02d/mirofish-pocket/releases/tag/v0.2.1) · [构建状态](https://github.com/lu0973-cb02d/mirofish-pocket/actions/workflows/android.yml) · [反馈问题](https://github.com/lu0973-cb02d/mirofish-pocket/issues)

手机直接连接你选择的模型服务，无需自建 MiroFish 服务器、安装 Python 或配置 Zep。模型推演需要联网和自己的 API Key，服务商可能收费。

## 本机工作台

1. 在 Android 8.0 或以上版本打开「连接」，填写兼容 Chat Completions 的 HTTPS 地址、模型 ID 和密钥。多角色推演需要能按提示生成 JSON 的模型。
2. 在工作台修改公交示例，或导入带文字层的 PDF、UTF-8 TXT 和 Markdown。每次最多 8 份，单份不超过 5 MB、PDF 不超过 80 页，合并后最多 10,000 个字符。扫描件需要先做文字识别。
3. 选择人数和轮数，核对目标地址与预计费用。多角色模式每人每轮单独请求一次，另有一次角色关系提取、一次报告规划和三次分节写作。例如 3 人 3 轮共 14 次，不含重试和采访。「深入」允许模型在报告阶段补查公开记录或关系图，每项目最多额外请求 2 次。
4. 「角色关系」里可查看来源摘录、诉求和个人记忆。「动态」支持按平台、关键词和互动热度浏览。角色看到的是已完成轮次的记录。静音隐藏对方行动，关注、转发和投票影响信息排序。
5. 多角色推演通过安卓前台服务执行，可切到其他应用。在连接页可管理通知权限，从通知或应用内暂停，当前请求结束后生效，打开「项目」继续。轮次之间可加入外部事件。中途退出可能丢失尚未保存的回复，重试可能再次计费。系统回收进程后不会自行重启任务。
6. 报告生成后可导出 Markdown、询问分析师或采访一位及全部角色。每位对象每次提问调用一次模型，每个项目最多 20 条采访记录。

### 数据与范围

- 资料、模型地址和名称、角色备忘、行动、报告和采访记录存入本机应用私有 SQLite 数据库。成功生成角色后开始存档。项目页可删除，已导出的文件需要另行管理。密钥仅在本次页面和正在运行的任务内存中使用，不写入项目。请勿将密钥放入服务地址。
- 模型调用会将资料和相关记录发送给所选服务商。个人备忘用于该角色自己的请求。模型回复可能不准确，推演用于探索假设。
- 这是 Android 原生实现。当前使用本机关系图、按轮次重建的信息流、关键词与 TF-IDF 相似度检索。没有内置原版 Zep Cloud、Python OASIS、神经网络嵌入索引或原版 ReAct 工具循环。尚未达到与服务器版完全相同的仿真规模、行为和输出。详见[移植范围](docs/port.md)。

## 快速推演和规则实验

快速推演由单个模型在共享对话中模拟全部角色，无本机项目存档。1、3、5 轮分别调用 3、5、7 次。追问另外调用一次。规则实验不联网，使用内置规则计算立场变化，只在本机保存最近一次输入。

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
