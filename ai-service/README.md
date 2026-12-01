# Delivery Workbench 内部生成服务

服务根据选定的来源快照生成任务拆分建议或接手说明。默认使用固定响应，也可接入兼容 Chat Completions 的模型服务。Python 在本机回环地址接收请求，Java 负责授权、读取资料、保存草案、采纳任务和发布接手说明。

## 安装与运行

使用 Python 3.11 或更高版本。从仓库根目录进入 `ai-service` 后执行以下命令。

```bash
python3 -m venv .venv
../scripts/direct .venv/bin/python -m pip --isolated install --index-url https://pypi.org/simple -r requirements.txt
.venv/bin/python -m unittest -v
read -rsp '输入与 Java 配置一致的内部服务密钥 ' WORKBENCH_AI_SERVICE_SECRET
printf '\n'
export WORKBENCH_AI_SERVICE_SECRET
.venv/bin/python -m uvicorn app:app --host 127.0.0.1 --port 8091 --no-access-log
```

如果系统的 Python 未提供 `ensurepip`，可用 `python3 -m venv --without-pip .venv` 创建环境，通过 `scripts/direct` 下载官方 PyPI 的 pip 轮包，然后在上述依赖安装命令前设置 `PYTHONPATH` 为该轮包的绝对路径。

健康检查为 `GET /internal/health`，生成为 `POST /internal/v1/generations:generate`，两者均要求 `Authorization: Bearer <service-secret>`。健康检查列出 `1.0`、`1.1`、`1.2` 与各自提示词。三个契约共用路径与 `default` 配置。

| 契约 | 类型与提示词 | 来源要求 | 固定结果标识 |
|---|---|---|---|
| `1.0` | `TASK_BREAKDOWN` / `task-breakdown-v1` | 1 至 20 份 `DOCUMENT`，`targetTaskRef` 为 `null` | `fixed-task-breakdown` |
| `1.1` | `HANDOVER` / `handover-v1` | 1 份 `TASK` 与 0 至 19 份 `DOCUMENT`。`targetTaskRef` 指向该任务来源，任务的 `version` 和 `headVersion` 使用正整数字符串 | `fixed-handover` |
| `1.2` | `HANDOVER` / `handover-v2` | 1 份由 `targetTaskRef` 指向的 `TASK`，其余最多 19 份 `DOCUMENT`、`COMMENT` 或 `ACTIVITY` | `fixed-handover` |

`COMMENT` 正文为所选修订的 Markdown，`version` 与 `headVersion` 分别为选定修订和当时头修订的 ID 字符串。`ACTIVITY` 的两个版本字段均为同一个活动 ID 字符串，正文为包含 `eventType` 和带时区 `occurredAt` 的 JSON 字符串。Java 校验可选活动名单和来源权限。

固定任务拆分返回父子建议、文档引用和联调提示。固定接手说明从目标任务 JSON 提取标题和目标，引用该任务作为 `RECORD`。若带有活动或评论，使用首个活动的事件类型和发生时间作为 `RECORD`，提示核对首个评论对应的 `STATEMENT`。接手说明有五个分段，每段最多 20 点。`RECORD` 和 `STATEMENT` 均须引用有效来源。契约 `1.2` 的 `RECORD` 至少有一个非评论来源。完整接口可从本地 `docs/design.md` 的「AI 生成与采纳」查阅。

服务校验身份、请求体大小、契约字段、生成期限和来源正文 SHA-256。错误响应保留可识别的契约版本、生成编号与尝试编号，契约版本无法识别时使用 `1.0`。单进程保留最近 4,096 个已接收尝试编号，重复请求返回 `409`。跨进程与重启后的尝试协调由 Java 持久化流程负责。`python -m unittest -v` 使用临时回环端口启动真实 Uvicorn，并用本地模拟模型服务验证三个契约。

## 可选模型配置

需要调用模型时，在 Python 终端启动 Uvicorn 前配置以下变量。将 URL 和模型 ID 换成获准处理所选项目资料的服务配置。

```bash
export WORKBENCH_AI_PROVIDER=chat-completions
export WORKBENCH_AI_MODEL_URL='https://provider.example/v1/chat/completions'
export WORKBENCH_AI_MODEL_ID='configured-model-id'
read -rsp '输入模型服务密钥 ' WORKBENCH_AI_MODEL_API_KEY
printf '\n'
export WORKBENCH_AI_MODEL_API_KEY
```

接口需支持 `response_format` 的 `json_object`、`max_completion_tokens` 和 `store: false`。URL 使用 HTTPS 完整路径。本机替身可用数字回环地址通过 HTTP 测试。模型密钥与内部服务密钥分别配置。模型的输入包括所选来源正文、临时引用和补充要求。`HANDOVER` 同时带来源类型和目标引用，并使用独立提示词。Python 验证完整输出后交给 Java。模型调用遵守生成期限，失败后由用户发起新的尝试。切回 `WORKBENCH_AI_PROVIDER=fixed` 并重启可恢复固定示例。健康检查只读取本地配置状态。 [Chat Completions 接口](https://developers.openai.com/api/reference/resources/chat/subresources/completions/methods/create)
