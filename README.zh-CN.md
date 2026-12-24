# 藏文词典 · Tibetan Dictionary

[![CI](https://github.com/hubowey/tibetan-dict/actions/workflows/ci.yml/badge.svg)](https://github.com/hubowey/tibetan-dict/actions/workflows/ci.yml)

纯本地、完全离线的 Android 藏文词典。自行导入 MDX 或 SQLite 词库，在纯文本中光标所在位置取词，支持藏文长句分词与闪卡复习。

[English README](README.md)

## 功能

- **自主导入词库**：导入 `.mdx`、`.db`，或自定义 `.tsv` / `.csv` / `.txt` 词表；可同时启用多部词典，结果按词典分组显示。
- **光标取词**：开启无障碍服务后，在纯文本输入框中，光标停在藏文词组所在位置即弹出小卡片显示释义。
- **长句分词**：音节级 Aho-Corasick 自动机 + 最长覆盖动态规划，`བོད་ཀྱི་སྐད་ཡིག` 切成 `བོད་ཀྱི` / `སྐད་ཡིག`；最大词长可在设置中从 4 调到 12 个音节。
- **容错匹配**：精确 → 词干 → 最接近词头 → 相似词，缺 tsheg、多写虚词也能找回词条。
- **闪卡复习**：查询成功可记为卡片（正面词头、背面释义），按间隔复习；自动记录可关闭。
- **语言**：界面默认跟随系统语言，也可固定为 English 或简体中文。

## 光标取词

可选的无障碍服务**只**监听聚焦纯文本输入框的光标与选区变化，取光标所在位置附近的藏文（对齐 tsheg 边界），弹出不抢焦点、不压暗屏幕的小卡片，打字不中断。

- 停留时长可选 **2 / 3 / 4 / 5 秒，或常驻不自动关闭**（设置 → 查词浮窗停留时长）。
- 手指按住卡片暂停倒计时，松手重新计时。
- 光标移到别的词，卡片跟着换内容。

这要求编辑器通过 Android 无障碍树暴露文本与光标（标准 `EditText` / `TextView`）。自绘编辑器（部分代码编辑器、Web 视图、Flutter/Canvas 输入）不提供这些数据，请改用划词查询。不使用 OCR，也不需要 root。

选中文本也可通过系统文本选择菜单（`PROCESS_TEXT` / `ACTION_SEND`）查询。

## 添加词库

- `.mdx`：MDict 词典，导入时转换词头与释义。
- `.db`：`tools/build_dict.py` 生成的 SQLite 结构。
- `.tsv` / `.csv` / `.txt`：UTF-8 词表，每行一条，词头与释义用制表符分隔，重复词头合并为多义项。

`tools/build_dict.py` 把 MDX 转成运行时 SQLite 结构（`words`、`senses`、FTS5 索引、音节列），依赖 `mdict_utils`，不参与 App 构建。词库内容版权归各自来源所有，再分发前请确认授权条款。

## 构建与测试

需要 Android 7.0（API 24）及以上、`targetSdk 37`、JDK 21 与 Android SDK；已自带 Gradle Wrapper。

```bash
./gradlew testDebugUnitTest   # 匹配、分词、调度等纯 JVM 单测
./gradlew assembleDebug       # debug APK -> app/build/outputs/apk/debug/
./gradlew assembleRelease     # release APK（请自行配置签名）
```

CI（`.github/workflows/ci.yml`）在每次向 `master` 推送和 PR 时跑单测并构建 debug APK。

## 目录结构

| 路径 | 内容 |
| --- | --- |
| `app/src/main/java/.../data` | 词典数据源（MDX、SQLite）、查询与层级排序、闪卡存储、词表导入。 |
| `app/src/main/java/.../match` | 音节自动机、最长覆盖分词器、容错匹配、分词设置。 |
| `app/src/main/java/.../tap` | 无障碍服务、光标取词、浮窗卡片。 |
| `app/src/main/java/.../ui` | Compose 界面与划词入口。 |
| `app/src/main/java/.../util` | 语言覆盖、日志导出。 |
| `app/src/test/java/...` | JVM 单测。 |

## 隐私

查词、导入与闪卡完全在设备上完成，无账号、无统计上报，查询链路不联网。无障碍服务只读取当前输入框的文本与光标位置；应用日志只在你主动导出时写到本地。

## 许可

本仓库目前未包含 `LICENSE` 文件。再分发应用前请联系仓库作者。
