"""Internal task generation for Delivery Workbench."""

import json
import os
from collections import OrderedDict
from contextlib import asynccontextmanager
from datetime import datetime, timezone
from hashlib import sha256
from hmac import compare_digest
from re import fullmatch
from typing import Annotated, Literal

from fastapi import Depends, FastAPI, Request
from fastapi.responses import JSONResponse, Response
from pydantic import AwareDatetime, BaseModel, ConfigDict, Field, ValidationError, field_validator

from chat_provider import MAX_RESPONSE_BYTES, MAX_RESPONSE_CHARACTERS, ChatProvider, ProviderFailure


DEFAULT_CONTRACT_VERSION = "1.0"
MODEL_PROFILE = "default"
CONTRACTS = {
    "1.0": ("TASK_BREAKDOWN", "task-breakdown-v1", {"DOCUMENT"}),
    "1.1": ("HANDOVER", "handover-v1", {"TASK", "DOCUMENT"}),
    "1.2": ("HANDOVER", "handover-v2", {"TASK", "DOCUMENT", "COMMENT", "ACTIVITY"}),
}
MAX_BODY_BYTES = 1024 * 1024
MAX_TEXT_CHARACTERS = 60_000
MAX_RECENT_ATTEMPTS = 4096

ID_PATTERN = r"[1-9][0-9]{0,18}"
Identifier = Annotated[str, Field(pattern=f"^{ID_PATTERN}$")]
SourceReference = Annotated[str, Field(min_length=1, max_length=32)]
SourceVersion = Annotated[str, Field(min_length=1, max_length=64)]


class Source(BaseModel):
    model_config = ConfigDict(strict=True, extra="forbid")

    ref: SourceReference
    type: Literal["DOCUMENT", "TASK", "COMMENT", "ACTIVITY"]
    version: SourceVersion
    headVersion: SourceVersion
    content: str
    sha256: Annotated[str, Field(pattern=r"^[a-f0-9]{64}$")]


class ActivitySnapshot(BaseModel):
    model_config = ConfigDict(strict=True, extra="forbid")

    eventType: Annotated[str, Field(pattern=r"^[A-Z][A-Z0-9_]{0,63}$")]
    occurredAt: Annotated[str, Field(max_length=64)]

    @field_validator("occurredAt")
    @classmethod
    def require_aware_timestamp(cls, value: str) -> str:
        if datetime.fromisoformat(value).tzinfo is None:
            raise ValueError("activity timestamp must include a timezone")
        return value


class GenerationRequest(BaseModel):
    model_config = ConfigDict(strict=True, extra="forbid")

    contractVersion: str
    generationId: Identifier
    attemptId: Identifier
    kind: str
    modelProfile: str
    promptVersion: str
    deadlineAt: AwareDatetime
    instructions: Annotated[str, Field(max_length=4000)]
    targetTaskRef: SourceReference | None
    sources: Annotated[list[Source], Field(min_length=1, max_length=20)]

    @field_validator("deadlineAt", mode="before")
    @classmethod
    def parse_iso_datetime(cls, value: object) -> datetime:
        if not isinstance(value, str):
            raise ValueError("deadlineAt must be an ISO 8601 string")
        return datetime.fromisoformat(value)


class RejectedRequest(Exception):
    def __init__(self, status: int, code: str, message: str, *, retryable: bool = False,
                 outcome_unknown: bool = False):
        super().__init__(message)
        self.status = status
        self.code = code
        self.retryable = retryable
        self.outcome_unknown = outcome_unknown


@asynccontextmanager
async def lifespan(application: FastAPI):
    secret = os.environ.get("WORKBENCH_AI_SERVICE_SECRET", "")
    if not secret or not secret.isascii() or not secret.isprintable() or " " in secret:
        raise RuntimeError("WORKBENCH_AI_SERVICE_SECRET must be a nonempty printable ASCII bearer token")
    application.state.service_secret = secret.encode("ascii")
    application.state.recent_attempts = OrderedDict()
    provider = ChatProvider.from_environment(secret)
    application.state.chat_provider = provider
    try:
        yield
    finally:
        if provider is not None:
            await provider.client.aclose()


app = FastAPI(lifespan=lifespan, docs_url=None, redoc_url=None, openapi_url=None)


@app.exception_handler(RejectedRequest)
async def rejection_response(request: Request, rejection: RejectedRequest) -> JSONResponse:
    headers = {"WWW-Authenticate": "Bearer"} if rejection.status == 401 else None
    return JSONResponse(
        status_code=rejection.status,
        headers=headers,
        content={
            "contractVersion": getattr(request.state, "contract_version", DEFAULT_CONTRACT_VERSION),
            "generationId": getattr(request.state, "generation_id", None),
            "attemptId": getattr(request.state, "attempt_id", None),
            "error": {
                "code": rejection.code,
                "message": str(rejection),
                "retryable": rejection.retryable,
                "outcomeUnknown": rejection.outcome_unknown,
            },
        },
    )


async def require_service_identity(request: Request) -> None:
    scheme, _, token = request.headers.get("authorization", "").partition(" ")
    matches = compare_digest(token.encode("utf-8"), request.app.state.service_secret)
    if scheme.lower() != "bearer" or not matches:
        raise RejectedRequest(401, "SERVICE_UNAUTHORIZED", "服务身份校验失败")


async def read_json_body(request: Request) -> bytearray:
    content_type = request.headers.get("content-type", "").partition(";")[0].strip().lower()
    if content_type != "application/json":
        raise RejectedRequest(400, "INVALID_INPUT", "请求须使用 application/json")
    body = bytearray()
    async for chunk in request.stream():
        if len(body) + len(chunk) > MAX_BODY_BYTES:
            raise RejectedRequest(413, "INPUT_TOO_LARGE", "请求体超过 1 MiB")
        body.extend(chunk)
    return body


def remember_request_identity(request: Request, body: bytearray) -> None:
    # Report only supported versions and safe correlation IDs on schema errors.
    try:
        data = json.loads(body)
    except (ValueError, RecursionError):
        return
    if isinstance(data, dict):
        version = data.get("contractVersion")
        if isinstance(version, str) and version in CONTRACTS:
            request.state.contract_version = version
        for key, attribute in (("generationId", "generation_id"), ("attemptId", "attempt_id")):
            value = data.get(key)
            if isinstance(value, str) and fullmatch(ID_PATTERN, value):
                setattr(request.state, attribute, value)


def validate_generation(payload: GenerationRequest) -> Source | None:
    contract = CONTRACTS.get(payload.contractVersion)
    if contract is None:
        raise RejectedRequest(422, "UNSUPPORTED_CONTRACT", "生成契约版本不受支持")
    kind, prompt, allowed_sources = contract
    if (payload.kind, payload.promptVersion) != (kind, prompt):
        raise RejectedRequest(422, "UNSUPPORTED_PROMPT", "生成类型或提示词版本不受支持")
    if payload.modelProfile != MODEL_PROFILE:
        raise RejectedRequest(422, "INVALID_PROFILE", "生成配置不受支持")
    if any(source.type not in allowed_sources for source in payload.sources):
        raise RejectedRequest(422, "INVALID_INPUT", "生成契约不支持所选来源类型")
    if len({source.ref for source in payload.sources}) != len(payload.sources):
        raise RejectedRequest(422, "INVALID_INPUT", "来源引用标识重复")
    task_sources = [source for source in payload.sources if source.type == "TASK"]
    target = None
    if payload.kind == "TASK_BREAKDOWN":
        if payload.targetTaskRef is not None:
            raise RejectedRequest(422, "INVALID_INPUT", "任务拆分仅接收文档来源，targetTaskRef 须为空")
    else:
        if len(task_sources) != 1 or payload.targetTaskRef != task_sources[0].ref:
            raise RejectedRequest(422, "INVALID_INPUT", "接手说明须引用唯一的目标任务来源")
        target = task_sources[0]
        if any(not fullmatch(r"[1-9][0-9]{0,9}", version) or int(version) > 2_147_483_647
               for version in (target.version, target.headVersion)):
            raise RejectedRequest(422, "INVALID_INPUT", "目标任务版本须为正整数字符串")
    if len(payload.instructions) + sum(len(source.content) for source in payload.sources) > MAX_TEXT_CHARACTERS:
        raise RejectedRequest(413, "INPUT_TOO_LARGE", "来源正文和补充要求合计超过 60,000 字符")
    if any(sha256(source.content.encode("utf-8")).hexdigest() != source.sha256 for source in payload.sources):
        raise RejectedRequest(422, "INVALID_INPUT", "来源正文与 SHA-256 不匹配")
    for source in payload.sources:
        if source.type in ("COMMENT", "ACTIVITY"):
            validate_additional_source(source)
    if payload.deadlineAt <= datetime.now(timezone.utc):
        raise RejectedRequest(504, "DEADLINE_EXCEEDED", "本次生成期限已到", retryable=True)
    return target


def validate_additional_source(source: Source) -> None:
    if any(not fullmatch(ID_PATTERN, version) or int(version) > 9_223_372_036_854_775_807
           for version in (source.version, source.headVersion)):
        raise RejectedRequest(422, "INVALID_INPUT", "评论修订与活动版本须为正整数 ID 字符串")
    if source.type == "ACTIVITY":
        if source.version != source.headVersion:
            raise RejectedRequest(422, "INVALID_INPUT", "活动版本与头版本须为同一个活动 ID")
        try:
            ActivitySnapshot.model_validate_json(source.content)
        except ValidationError:
            raise RejectedRequest(422, "INVALID_INPUT", "活动正文须含事件类型与带时区的发生时间") from None


def fixed_result(source_ref: str) -> dict:
    return {
        "kind": "TASK_BREAKDOWN",
        "tasks": [
            {
                "proposalKey": "t1",
                "parentProposalKey": None,
                "title": "梳理团队邀请流程",
                "goal": "核对邀请入口、成员资格和失败反馈",
                "expectedOutcome": "整理可逐项验收的邀请流程",
                "acceptanceCriteria": [{"key": "ac1", "text": "邀请流程及拒绝条件可逐项复核"}],
                "openQuestions": [{"key": "q1", "text": "邀请是否需要对方确认？"}],
                "assumptions": [],
                "sourceRefs": [source_ref],
            },
            {
                "proposalKey": "t2",
                "parentProposalKey": "t1",
                "title": "核对重复邀请的处理方式",
                "goal": "验证同一成员重复接受邀请时的行为",
                "expectedOutcome": "记录重复邀请的验收用例",
                "acceptanceCriteria": [{"key": "ac1", "text": "重复操作的结果可以复现"}],
                "openQuestions": [],
                "assumptions": [],
                "sourceRefs": [source_ref],
            },
        ],
        "questions": [{"text": "请对照材料核对邀请审批要求", "sourceRefs": [source_ref]}],
        "warnings": [{"code": "FIXED_DEMO", "message": "固定联调示例，请对照所选资料核验后再采纳", "sourceRefs": []}],
    }


def fixed_handover_result(target: Source, sources: list[Source]) -> dict:
    try:
        snapshot = json.loads(target.content)
    except (ValueError, RecursionError):
        snapshot = None
    title = snapshot_text(snapshot, "title", 196)
    goal = snapshot_text(snapshot, "goal", 2000)
    points = []
    if goal is not None:
        points.append({"text": goal, "basis": "RECORD", "sourceRefs": [target.ref]})
    activity = next((source for source in sources if source.type == "ACTIVITY"), None)
    comment = next((source for source in sources if source.type == "COMMENT"), None)
    progress = []
    if activity is not None:
        event = json.loads(activity.content)
        progress.append({"text": f"活动记录 {event['eventType']}，发生于 {event['occurredAt']}。",
                         "basis": "RECORD", "sourceRefs": [activity.ref]})
    question = ("请对照所选资料补充决策、进展与阻碍。" if activity is not None or comment is not None
                else "当前固定示例未整理决策、进展与阻碍，请核对来源并补充可查证记录。")
    questions = [{"text": question, "basis": "INFERENCE", "sourceRefs": []}]
    if comment is not None:
        questions.append({"text": "所选评论包含成员陈述，请打开对应修订核对具体内容。",
                          "basis": "STATEMENT", "sourceRefs": [comment.ref]})
    return {
        "kind": "HANDOVER",
        "title": f"{title}接手说明" if title is not None else "任务接手说明",
        "sections": [
            {"type": "GOAL", "points": points},
            {"type": "DECISIONS", "points": []},
            {"type": "PROGRESS", "points": progress},
            {"type": "BLOCKERS", "points": []},
            {"type": "QUESTIONS", "points": questions},
        ],
        "warnings": [{"code": "FIXED_DEMO", "message": "固定联调示例，请对照所选资料核验后再发布", "sourceRefs": []}],
    }


def snapshot_text(snapshot: object, field: str, max_length: int) -> str | None:
    value = snapshot.get(field) if isinstance(snapshot, dict) else None
    if not isinstance(value, str) or not value.strip() or len(value) > max_length:
        return None
    try:
        value.encode("utf-8")
    except UnicodeEncodeError:
        return None
    return value


@app.get("/internal/health", dependencies=[Depends(require_service_identity)])
async def health() -> dict:
    return {"status": "UP", "contractVersions": list(CONTRACTS),
            "promptVersions": [prompt for _, prompt, _ in CONTRACTS.values()]}


@app.post("/internal/v1/generations:generate", dependencies=[Depends(require_service_identity)])
async def generate(request: Request) -> Response:
    body = await read_json_body(request)
    try:
        payload = GenerationRequest.model_validate_json(body)
    except ValidationError:
        remember_request_identity(request, body)
        raise RejectedRequest(422, "INVALID_INPUT", "生成请求字段或格式不符合契约") from None

    request.state.generation_id = payload.generationId
    request.state.attempt_id = payload.attemptId
    if payload.contractVersion in CONTRACTS:
        request.state.contract_version = payload.contractVersion
    target = validate_generation(payload)
    # This synchronous section runs on the event loop, keeping the check and insert together.
    recent_attempts = request.app.state.recent_attempts
    if payload.attemptId in recent_attempts:
        raise RejectedRequest(409, "DUPLICATE_ATTEMPT", "本进程已接收该尝试", outcome_unknown=True)
    recent_attempts[payload.attemptId] = None
    if len(recent_attempts) > MAX_RECENT_ATTEMPTS:
        recent_attempts.popitem(last=False)

    provider = request.app.state.chat_provider
    if provider is None:
        if target is None:
            model = "fixed-task-breakdown"
            result = fixed_result(payload.sources[0].ref)
        else:
            model = "fixed-handover"
            result = fixed_handover_result(target, payload.sources)
        usage = {"inputTokens": None, "outputTokens": None}
    else:
        sources = [{"ref": source.ref, "content": source.content} if target is None
                   else {"ref": source.ref, "content": source.content, "type": source.type}
                   for source in payload.sources]
        try:
            model, result, usage = await provider.generate(
                payload.instructions,
                sources,
                payload.deadlineAt,
                prompt_version=payload.promptVersion,
                target_task_ref=payload.targetTaskRef,
            )
        except ProviderFailure as failure:
            raise RejectedRequest(failure.status, failure.code, str(failure), retryable=failure.retryable,
                                  outcome_unknown=failure.outcome_unknown) from None

    response = {
        "contractVersion": payload.contractVersion,
        "generationId": payload.generationId,
        "attemptId": payload.attemptId,
        "modelProfile": MODEL_PROFILE,
        "modelId": model,
        "promptVersion": payload.promptVersion,
        "result": result,
        "usage": usage,
    }
    encoded = json.dumps(response, ensure_ascii=False, separators=(",", ":"))
    wire = encoded.encode("utf-8")
    if len(encoded) > MAX_RESPONSE_CHARACTERS or len(wire) > MAX_RESPONSE_BYTES:
        raise RejectedRequest(502, "INVALID_MODEL_OUTPUT", "模型输出超过大小限制", retryable=True)
    return Response(content=wire, media_type="application/json")
