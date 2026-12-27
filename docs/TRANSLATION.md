# 英译中、日译中同传服务选型

## 当前接入

Booth 的两个客户端均使用火山引擎 AST。当前 WebSocket 地址为 `wss://openspeech.bytedance.com/api/v4/ast/v2/translate`，默认资源为 `volc.service_type.10053`。两项均与[豆包同声传译大模型 2.0 接口](https://docs.volcengine.com/docs/doubao-voice/simultaneous-interpretation?lang=zh)一致。未找到官方公布的更新专用 AST 路径。

[旧接口文档](https://docs.volcengine.com/docs/doubao-voice/simultaneous-interpretation2-0-api-access-documentation?lang=zh)也列出相同地址和资源。需要确认实际模型时，先核对控制台中开通的服务，再凭响应头的 `X-Tt-Logid` 向厂商核查。仅看 URL 不能判断账号实际使用的模型版本。

新接入可以填写一个 API Key。使用旧版应用凭据时选择 App Key 和 Access Key。两种模式的请求头互斥。切换密钥后建议先测试连接，再开始采集。

| 方向 | 推荐设置 | 实际关注点 |
| --- | --- | --- |
| 英译中 | `en → zh`，看课或视频先选仅字幕 | 用含人名、缩写、数字的片段检验准确性。可进一步测试火山的中英热词和术语引导 |
| 日译中 | 明确指定 `ja → zh`，可选仅字幕或语音同传 | 重点检查句尾否定、敬语、人名、金额和时间。不要依赖中英混合识别处理日文 |

这两个方向都能返回原文和中文译文，`s2s` 模式还会返回译音。官方资料列出的术语引导方向未明确包含日译中。Booth 当前没有开放术语表设置。[火山接入必读](https://docs.volcengine.com/docs/doubao-voice/simultaneous-interpretation-1?lang=zh)

## 实测范围

- 在 Mac 的 JVM 中运行 Android 构建出的 Kotlin 客户端，使用旧版双密钥、`s2t`、16 kHz 单声道 PCM 和 100 ms 分包。英文测试文件的前 7 秒得到 2 组定稿，约 5 秒的合成日语得到 3 组，均包含原文、中文译文和时间码。日文样本中的上午十点、不要忘记带资料均得以保留。短样本只能验证链路。
- Android 17 模拟器上单独验证了从另一个应用采集播放音频、悬浮显示、停止释放和 Opus 播放。未把真实服务凭据写入模拟器或安装包。
- 单 API Key 的请求头通过本地测试，尚未用该类凭据联网。以下其他供应商是文档调研，未在 Booth 中接入或使用真实付费账号横向评测。

## 候选服务

| 服务 | 是否符合 Booth 的用法 | 接入差异 |
| --- | --- | --- |
| [阿里云百炼 Qwen LiveTranslate](https://help.aliyun.com/zh/model-studio/qwen3-5-livetranslate-flash-realtime) | 优先对比。支持英文、日文输入和中文输出，能在服务端关闭译音，保留字幕。适合先比较日译中的分句和字幕稳定性 | `qwen3.8-livetranslate-flash-realtime` 自动识别源语。复用 16 kHz 输入，按事件 ID 对齐转写与译文，接收 PCM 译音。需单独的 API Key 和同地域业务空间 |
| [Azure Speech Live Interpreter](https://learn.microsoft.com/en-us/azure/ai-services/speech-service/how-to-use-live-interpreter) | 能同时得到原文、译文和可选语音，适合比较不同地区的网络时延 | SDK 区分中间结果与最终结果，可不指定音色。先确认[区域](https://learn.microsoft.com/en-us/azure/ai-services/speech-service/regions)与[语言支持](https://learn.microsoft.com/en-us/azure/ai-services/speech-service/language-support) |
| [OpenAI Realtime Translation](https://developers.openai.com/api/docs/guides/realtime-translation) | 适合测试连续译音。要同时展示原文，需配置源语转写 | [官方示例](https://developers.openai.com/cookbook/examples/voice_solutions/realtime_translation_guide)使用 24 kHz 输入。应核对源语转写费用和[可用地区](https://help.openai.com/en/articles/7947663-chatgpt-and-openai-api-supported-countries-and-territories) |
| [Gemini Live Translate](https://aistudio.google.com/docs/live-api/live-translate) | 可同时开启输入、输出转写，适合测试专名和术语 | 中文目标语言为 `zh-Hans`。应验证长会话切换和字幕对齐，先核对[区域](https://aistudio.google.com/docs/available-regions) |

**成本估算**　按公开的后付费单价，假设输入音频 1 小时，计费文本输出 1 万 token，生成译音 30 分钟。音频和文本用量都随实际内容变化，表中不含赠送额度、折扣和其他费用。

| 服务 | 输入音频每小时 | 文本每万输出 token | 译音每小时 | 例子中的仅字幕 / 含译音 |
| --- | ---: | ---: | ---: | ---: |
| [火山同传](https://docs.volcengine.com/docs/doubao-voice/billing-instructions?lang=zh) | ¥1.80 | ¥0.80 | ¥27.00 | ¥2.60 / ¥16.10 |
| [百炼北京](https://help.aliyun.com/zh/model-studio/qwen3-8-livetranslate-flash-realtime) | ¥1.008 | ¥1.00 | ¥7.20 | ¥2.01 / ¥5.61 |

供应商的 token 定义、语音活动检测和输出时长不同，实际费用要用同一段内容的用量记录计算。关闭客户端音量仍可能产生服务端译音费用。

## 如何比较替代方案

建议保留当前已经验证的火山链路，先用同一批英文访谈、日文对话和专业讲解对比百炼。在相同网络下分别测试仅字幕和语音同传，记录第一条可读译文、句末到定稿、首段译音的中位数与 P95，复核漏句、改写、时间码和术语。厂商宣传的首包时延与完整句子的定稿时延不可直接比较。
