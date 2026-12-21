# Android 移植范围

参考项目为 [MiroFish Server App](https://github.com/lu0973-cb02d/mirofish-server-app) 中的图谱、模拟和报告工作流。Pocket 独立维护，Android 进程直接调用 Java 模块，没有 Flask、监听端口或远程项目数据库。

| 能力 | 本机实现 | 当前限制 |
|---|---|---|
| 资料 | Documents 通过系统选择器读取 TXT、MD、PDF，可多选 | 仅文字层，输入总长有限制 |
| 实体与关系 | Studio 检查名称唯一性、关系目标、摘录是否来自原文，提取带引文的关系，按轮次写入互动边，支持两跳检索 | 每个角色有一个主要关系，未实现完整自定义本体和跨文档实体消歧 |
| 社交模拟 | Social 按已完成轮次重建短动态和论坛信息流，处理回复、投票、点赞、关注、静音、引用和转发 | 每角色每轮一次模型决策，同时产生两种内容。没有 Python OASIS 运行时和完整推荐系统 |
| 记忆 | 按角色隔离备忘，公开行动可被后续轮次读取 | 非 Zep 时序知识图谱，不提供向量检索 |
| 报告 | Research 规划三节、检索关键词与关联记录、统计互动、分别撰写并保存 | 不循环执行任意代理工具，不支持实时外网检索 |
| 项目 | SQLite 每步存档、失败恢复、重新推演、删除、Markdown 导出 | 串行执行，不保证息屏后持续运行 |
| 采访 | 分析师、单人及全部角色采访，保留同对象历史 | 只在报告完成后开放 |

## 复测

在只用于测试的空白模拟器上执行。使用临时本地 HTTPS 测试服务，不需要真实密钥。只在测试进程里信任临时证书。

```sh
npm test
bash gradlew assembleDebug assembleDebugAndroidTest lintDebug
python3 tests/android_smoke.py
```

测试验证 Android 页面渲染、旋转、快速推演、限流后重新打开本机项目、外部事件、记忆隔离、关注排序、静音过滤、投票和转发统计、分节报告、单人采访与删除。模拟接口使用固定 JSON，无法检验真实模型的推理质量。

PDF 解析使用 [PdfBox-Android](https://github.com/TomRoush/PdfBox-Android) 2.0.27.0。应用通过系统文件选择器访问用户选择的文件，不申请全盘存储权限。
