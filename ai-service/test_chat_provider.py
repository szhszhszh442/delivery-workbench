"""Full Python HTTP flow with a local, synthetic Chat Completions provider."""

import json
import os
import unittest
from datetime import datetime, timedelta, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from queue import Empty, Queue
from threading import Thread
from time import monotonic, sleep
from unittest.mock import patch

from app import fixed_result
from chat_provider import ChatProvider
from test_service import GENERATE_PATH, TEST_SECRET, UvicornContractCase


PROVIDER_KEY = "synthetic-provider-key"
PROVIDER_PATH = "/v1/chat/completions"


class MockChatHandler(BaseHTTPRequestHandler):
    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        self.server.requests.put((self.path, dict(self.headers), body))
        try:
            status, body, delay = self.server.responses.get_nowait()
        except Empty:
            status, body, delay = 500, b"unexpected request", 0
        sleep(delay)
        self.send_response(status)
        if status == 307:
            self.send_header("Location", "/redirected")
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        try:
            self.wfile.write(body)
        except (BrokenPipeError, ConnectionResetError):
            pass

    def log_message(self, format, *args):
        pass


class ChatProviderHttpTests(UvicornContractCase):
    @classmethod
    def setUpClass(cls):
        provider = ThreadingHTTPServer(("127.0.0.1", 0), MockChatHandler)
        provider.requests = Queue()
        provider.responses = Queue()
        cls.provider = provider
        cls.addClassCleanup(provider.server_close)
        worker = Thread(target=provider.serve_forever, daemon=True)
        worker.start()
        cls.addClassCleanup(worker.join, 5)
        cls.addClassCleanup(provider.shutdown)
        cls.environment = {
            "WORKBENCH_AI_PROVIDER": "chat-completions",
            "WORKBENCH_AI_MODEL_URL": f"http://127.0.0.1:{provider.server_port}{PROVIDER_PATH}",
            "WORKBENCH_AI_MODEL_ID": "requested-model",
            "WORKBENCH_AI_MODEL_API_KEY": PROVIDER_KEY,
            "HTTP_PROXY": "http://127.0.0.1:1",
            "NO_PROXY": "",
        }
        super().setUpClass()

    def queue_response(self, response, *, status=200, delay=0):
        if not isinstance(response, bytes):
            response = json.dumps(response, ensure_ascii=False).encode("utf-8")
        self.provider.responses.put((status, response, delay))

    def sample_result(self):
        result = fixed_result("picked-document")
        result["warnings"] = []
        return result

    def completion(self, result=None):
        if result is None:
            result = self.sample_result()
        return {
            "model": "actual-model-2026",
            "choices": [{"finish_reason": "stop", "message": {
                "role": "assistant", "content": json.dumps(result, ensure_ascii=False, separators=(",", ":")),
            }}],
            "usage": {"prompt_tokens": 273, "completion_tokens": 152, "total_tokens": 425},
        }

    def provider_request(self):
        posted = self.provider.requests.get_nowait()
        self.assertTrue(self.provider.requests.empty())
        return posted

    def error_from_provider(self, status, code, payload=None):
        if payload is None:
            payload = self.payload()
        body = self.assert_error(self.request("POST", GENERATE_PATH, payload), status, code,
                                 contract_version=payload["contractVersion"])
        self.provider_request()
        self.assertEqual(body["generationId"], payload["generationId"])
        self.assertEqual(body["attemptId"], payload["attemptId"])
        self.assertNotIn("provider-private-details", json.dumps(body))
        return body["error"]

    def test_sends_only_selected_content_and_returns_validated_result_and_usage(self):
        self.queue_response(self.completion())
        payload = self.payload()
        status, response = self.request("POST", GENERATE_PATH, payload)
        self.assertEqual(status, 200)
        for key in ("contractVersion", "generationId", "attemptId", "modelProfile", "promptVersion"):
            self.assertEqual(response[key], payload[key])
        self.assertEqual(response["modelId"], "actual-model-2026")
        self.assertEqual(response["usage"], {"inputTokens": 273, "outputTokens": 152})
        self.assertEqual(response["result"], self.sample_result())
        path, headers, request = self.provider_request()
        self.assertEqual(path, PROVIDER_PATH)
        self.assertEqual(headers["Authorization"], f"Bearer {PROVIDER_KEY}")
        self.assertNotIn(TEST_SECRET, str(headers))
        self.assertEqual(request["model"], "requested-model")
        self.assertEqual(request["response_format"], {"type": "json_object"})
        self.assertEqual(request["max_completion_tokens"], 4096)
        self.assertIs(request["stream"], False)
        self.assertIs(request["store"], False)
        self.assertNotIn("tools", request)
        system, user = request["messages"]
        self.assertEqual(system["role"], "system")
        self.assertNotIn(payload["instructions"], system["content"])
        self.assertEqual(user["role"], "user")
        self.assertEqual(json.loads(user["content"]), {
            "instructions": payload["instructions"],
            "sources": [{key: payload["sources"][0][key] for key in ("ref", "content")}],
        })
        self.assertNotIn(PROVIDER_KEY, str(request))

    def test_health_auth_invalid_inputs_and_repeat_do_not_dispatch(self):
        self.assertEqual(self.request("GET", "/internal/health")[0], 200)
        payload = self.payload()
        self.assert_error(self.request("POST", GENERATE_PATH, payload, token="wrong"), 401, "SERVICE_UNAUTHORIZED")
        malformed = self.payload()
        malformed["sources"][0]["sha256"] = "0" * 64
        self.assert_error(self.request("POST", GENERATE_PATH, malformed), 422, "INVALID_INPUT")
        expired = self.payload()
        expired["deadlineAt"] = datetime.now(timezone.utc).isoformat()
        self.assert_error(self.request("POST", GENERATE_PATH, expired), 504, "DEADLINE_EXCEEDED")
        self.assertTrue(self.provider.requests.empty())
        self.queue_response(self.completion())
        self.assertEqual(self.request("POST", GENERATE_PATH, payload)[0], 200)
        self.provider_request()
        self.assert_error(self.request("POST", GENERATE_PATH, payload), 409, "DUPLICATE_ATTEMPT")
        self.assertTrue(self.provider.requests.empty())

    def test_nullable_usage_and_rejects_unexpected_provider_usage(self):
        completion = self.completion()
        del completion["usage"]
        self.queue_response(completion)
        status, response = self.request("POST", GENERATE_PATH, self.payload())
        self.assertEqual(status, 200)
        self.assertEqual(response["usage"], {"inputTokens": None, "outputTokens": None})
        self.provider_request()
        for invalid in (-1, True, "2", 2_147_483_648):
            with self.subTest(invalid=invalid):
                completion = self.completion()
                completion["usage"]["prompt_tokens"] = invalid
                self.queue_response(completion)
                self.error_from_provider(502, "INVALID_MODEL_OUTPUT")

    def test_rejects_invalid_hierarchy_fields_and_source_references(self):
        for label, mutate in {
            "unknown-task-ref": lambda result: result["tasks"][0]["sourceRefs"].append("unselected"),
            "unknown-assumption-ref": lambda result: result["tasks"][0]["assumptions"].append(
                {"text": "待核对", "sourceRefs": ["unselected"]}),
            "unknown-warning-ref": lambda result: result["warnings"].append(
                {"code": "WARNING", "message": "待核对", "sourceRefs": ["unselected"]}),
            "duplicate-question-ref": lambda result: result["questions"][0]["sourceRefs"].append("picked-document"),
            "unknown-parent": lambda result: result["tasks"][1].update(parentProposalKey="missing"),
            "self-parent": lambda result: result["tasks"][0].update(parentProposalKey="t1"),
            "second-child-level": lambda result: result["tasks"].append(
                {**result["tasks"][1], "proposalKey": "t3", "parentProposalKey": "t2"}),
            "duplicate-key": lambda result: result["tasks"][1].update(proposalKey="t1"),
            "provider-private-details": lambda result: result["tasks"][0].update(assignee="provider-private-details"),
            "missing-parent-field": lambda result: result["tasks"][0].pop("parentProposalKey"),
        }.items():
            with self.subTest(label=label):
                result = self.sample_result()
                mutate(result)
                self.queue_response(self.completion(result))
                self.error_from_provider(502, "INVALID_MODEL_OUTPUT")

    def test_rejects_truncated_tool_refusal_and_malformed_responses(self):
        for label, mutate in {
            "truncated": lambda choice: choice.update(finish_reason="length"),
            "tool": lambda choice: choice["message"].update(tool_calls=[{"id": "provider-private-details"}]),
            "refusal": lambda choice: choice["message"].update(refusal="provider-private-details"),
            "malformed-content": lambda choice: choice["message"].update(content="irrelevant provider-private-details"),
        }.items():
            with self.subTest(label=label):
                completion = self.completion()
                mutate(completion["choices"][0])
                self.queue_response(completion)
                self.error_from_provider(502, "INVALID_MODEL_OUTPUT")
        self.queue_response(b"bad provider-private-details")
        self.error_from_provider(502, "INVALID_MODEL_OUTPUT")

    def test_maps_upstream_errors_and_never_follows_redirects(self):
        for upstream, expected, code in (
            (400, 413, "INPUT_TOO_LARGE"),
            (429, 429, "MODEL_RATE_LIMITED"),
            (307, 502, "MODEL_UNAVAILABLE"),
            (500, 502, "MODEL_UNAVAILABLE"),
            (504, 504, "MODEL_TIMEOUT"),
        ):
            with self.subTest(upstream=upstream):
                self.queue_response({"error": {"code": "context_length_exceeded", "message": "provider-private-details"}},
                                    status=upstream)
                error = self.error_from_provider(expected, code)
                self.assertEqual(error["retryable"], upstream != 400)
                self.assertEqual(error["outcomeUnknown"], upstream == 504)

    def test_bounds_provider_wait_and_output(self):
        payload = self.payload()
        payload["deadlineAt"] = (datetime.now(timezone.utc) + timedelta(seconds=1)).isoformat()
        self.queue_response(self.completion(), delay=2)
        before = monotonic()
        timeout = self.error_from_provider(504, "MODEL_TIMEOUT", payload)
        self.assertTrue(timeout["retryable"])
        self.assertTrue(timeout["outcomeUnknown"])
        self.assertLess(monotonic() - before, 1.5)

        self.queue_response(b" " * (1024 * 1024 + 1))
        self.error_from_provider(502, "INVALID_MODEL_OUTPUT")
        result = self.sample_result()
        result["tasks"][0]["goal"] += "界" * (60_000 - len(json.dumps(result, ensure_ascii=False, separators=(",", ":"))))
        self.queue_response(self.completion(result))
        self.error_from_provider(502, "INVALID_MODEL_OUTPUT")

    def handover_result(self):
        return {
            "kind": "HANDOVER",
            "title": "团队邀请接手说明",
            "sections": [
                {"type": "GOAL", "points": [{"text": "实现项目邀请", "basis": "RECORD", "sourceRefs": ["target-task"]}]},
                {"type": "DECISIONS", "points": []},
                {"type": "PROGRESS", "points": []},
                {"type": "BLOCKERS", "points": []},
                {"type": "QUESTIONS", "points": [{"text": "谁能发出邀请？", "basis": "INFERENCE", "sourceRefs": []}]},
            ],
            "warnings": [],
        }

    def test_handover_dispatches_its_own_prompt_and_selected_typed_sources(self):
        result = self.handover_result()
        self.queue_response(self.completion(result))
        payload = self.handover_payload()
        status, response = self.request("POST", GENERATE_PATH, payload)
        self.assertEqual(status, 200)
        self.assertEqual(response["contractVersion"], "1.1")
        self.assertEqual(response["promptVersion"], "handover-v1")
        self.assertEqual(response["modelId"], "actual-model-2026")
        self.assertEqual(response["result"], result)
        _, _, request = self.provider_request()
        system, user = request["messages"]
        self.assertIn("HANDOVER", system["content"])
        self.assertNotIn("TASK_BREAKDOWN", system["content"])
        self.assertEqual(json.loads(user["content"]), {
            "instructions": payload["instructions"],
            "targetTaskRef": "target-task",
            "sources": [{key: source[key] for key in ("ref", "type", "content")} for source in payload["sources"]],
        })

    def test_handover_rejects_incomplete_sections_and_invalid_evidence(self):
        for label, mutate in {
            "missing-section": lambda result: result["sections"].pop(),
            "duplicate-section": lambda result: result["sections"][1].update(type="GOAL"),
            "unknown-section": lambda result: result["sections"][1].update(type="STATUS"),
            "missing-record-source": lambda result: result["sections"][0]["points"][0].update(sourceRefs=[]),
            "missing-statement-source": lambda result: result["sections"][-1]["points"][0].update(basis="STATEMENT"),
            "unknown-inference-source": lambda result: result["sections"][-1]["points"][0].update(sourceRefs=["unknown"]),
            "duplicate-source": lambda result: result["sections"][0]["points"][0]["sourceRefs"].append("target-task"),
            "unknown-warning-source": lambda result: result["warnings"].append(
                {"code": "TEST", "message": "provider-private-details", "sourceRefs": ["unknown"]}),
            "oversized-point": lambda result: result["sections"][0]["points"][0].update(text="字" * 2001),
        }.items():
            with self.subTest(label=label):
                result = self.handover_result()
                mutate(result)
                self.queue_response(self.completion(result))
                self.error_from_provider(502, "INVALID_MODEL_OUTPUT", self.handover_payload())
        self.queue_response(self.completion())
        self.error_from_provider(502, "INVALID_MODEL_OUTPUT", self.handover_payload())

    def test_handover_v2_dispatches_typed_evidence_with_its_own_prompt(self):
        payload = self.handover_evidence_payload()
        result = self.handover_result()
        result["sections"][2]["points"] = [
            {"text": "任务已开始。", "basis": "RECORD", "sourceRefs": ["selected-activity", "selected-comment"]},
            {"text": "成员提出复核重复邀请。", "basis": "STATEMENT", "sourceRefs": ["selected-comment"]},
        ]
        self.queue_response(self.completion(result))
        status, response = self.request("POST", GENERATE_PATH, payload)
        self.assertEqual(status, 200)
        self.assertEqual(response["contractVersion"], "1.2")
        self.assertEqual(response["promptVersion"], "handover-v2")
        self.assertEqual(response["result"], result)
        _, _, request = self.provider_request()
        system, user = request["messages"]
        self.assertIn("COMMENT 是成员陈述", system["content"])
        self.assertIn("ACTIVITY 是业务系统的正式活动记录", system["content"])
        self.assertNotIn(payload["sources"][-2]["content"], system["content"])
        self.assertEqual(json.loads(user["content"]), {
            "instructions": payload["instructions"],
            "targetTaskRef": "target-task",
            "sources": [{key: source[key] for key in ("ref", "type", "content")} for source in payload["sources"]],
        })

    def test_handover_v2_rejects_record_supported_only_by_comments(self):
        payload = self.handover_evidence_payload()
        payload["sources"].append({**payload["sources"][-2], "ref": "another-comment", "version": "801"})
        result = self.handover_result()
        result["sections"][2]["points"] = [
            {"text": "provider-private-details", "basis": "RECORD", "sourceRefs": ["selected-comment", "another-comment"]},
        ]
        self.queue_response(self.completion(result))
        self.error_from_provider(502, "INVALID_MODEL_OUTPUT", payload)


class ChatProviderConfigurationTests(unittest.TestCase):
    def test_fixed_mode_never_uses_provider_settings(self):
        with patch.dict(os.environ, {"WORKBENCH_AI_MODEL_URL": "invalid"}, clear=True):
            self.assertIsNone(ChatProvider.from_environment(TEST_SECRET))

    def test_incomplete_and_insecure_configurations_fail_without_echoing_credentials(self):
        configured = {
            "WORKBENCH_AI_PROVIDER": "chat-completions",
            "WORKBENCH_AI_MODEL_URL": "https://provider.invalid/v1/chat/completions",
            "WORKBENCH_AI_MODEL_ID": "model",
            "WORKBENCH_AI_MODEL_API_KEY": PROVIDER_KEY,
        }
        for env_var, invalid in (
            ("WORKBENCH_AI_PROVIDER", "unknown"),
            ("WORKBENCH_AI_MODEL_URL", "http://provider.invalid/v1/chat/completions"),
            ("WORKBENCH_AI_MODEL_URL", "https://user:provider-private-details@provider.invalid/api"),
            ("WORKBENCH_AI_MODEL_URL", "https://provider.invalid/api?key=provider-private-details"),
            ("WORKBENCH_AI_MODEL_ID", ""),
            ("WORKBENCH_AI_MODEL_API_KEY", ""),
            ("WORKBENCH_AI_MODEL_API_KEY", TEST_SECRET),
        ):
            with self.subTest(env_var=env_var), patch.dict(os.environ, {**configured, env_var: invalid}, clear=True):
                with self.assertRaises(RuntimeError) as error:
                    ChatProvider.from_environment(TEST_SECRET)
                self.assertNotIn("provider-private-details", str(error.exception))
                self.assertNotIn(TEST_SECRET, str(error.exception))
