"""HTTP contract tests against a real Uvicorn listener on an ephemeral loopback port."""

import json
import os
import socket
import unittest
from datetime import datetime, timedelta, timezone
from hashlib import sha256
from http.client import HTTPConnection
from itertools import count
from threading import Thread
from time import monotonic, sleep
from unittest.mock import patch

import uvicorn

from app import app


GENERATE_PATH = "/internal/v1/generations:generate"
TEST_SECRET = "local-uvicorn-contract-test"


class UvicornContractCase(unittest.TestCase):
    attempts = count(1)
    environment = {"WORKBENCH_AI_PROVIDER": "fixed"}

    @classmethod
    def setUpClass(cls):
        environment = patch.dict(os.environ, {"WORKBENCH_AI_SERVICE_SECRET": TEST_SECRET, **cls.environment})
        environment.start()
        cls.addClassCleanup(environment.stop)
        listener = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        cls.addClassCleanup(listener.close)
        listener.bind(("127.0.0.1", 0))
        cls.port = listener.getsockname()[1]
        server = uvicorn.Server(uvicorn.Config(app, log_level="warning", access_log=False))
        worker = Thread(target=server.run, kwargs={"sockets": [listener]}, daemon=True)
        worker.start()

        def stop_server():
            server.should_exit = True
            worker.join(timeout=5)

        cls.addClassCleanup(stop_server)
        deadline = monotonic() + 5
        while not server.started and worker.is_alive() and monotonic() < deadline:
            sleep(0.01)
        if not server.started:
            raise RuntimeError("Uvicorn did not start")

    def request(self, method, path, payload=None, *, token=TEST_SECRET, content_type="application/json"):
        headers = {"X-Request-Id": "contract-test"}
        if token is not None:
            headers["Authorization"] = f"Bearer {token}"
        if payload is not None:
            headers["Content-Type"] = content_type
        body = json.dumps(payload, ensure_ascii=False).encode("utf-8") if isinstance(payload, dict) else payload
        connection = HTTPConnection("127.0.0.1", self.port, timeout=5)
        try:
            connection.request(method, path, body=body, headers=headers)
            result = connection.getresponse()
            return result.status, json.loads(result.read())
        finally:
            connection.close()

    def payload(self):
        content = "团队邀请需求：核对已有空间成员的邀请。"
        return {
            "contractVersion": "1.0",
            "generationId": "701",
            "attemptId": str(next(self.attempts)),
            "kind": "TASK_BREAKDOWN",
            "modelProfile": "default",
            "promptVersion": "task-breakdown-v1",
            "deadlineAt": (datetime.now(timezone.utc) + timedelta(seconds=90)).isoformat(),
            "instructions": "核对验收范围",
            "targetTaskRef": None,
            "sources": [{"ref": "picked-document", "type": "DOCUMENT", "version": "501", "headVersion": "502",
                         "content": content, "sha256": sha256(content.encode("utf-8")).hexdigest()}],
        }

    def handover_payload(self):
        content = json.dumps({"title": "团队邀请", "goal": "负责人可邀请已有空间成员加入项目", "status": "IN_PROGRESS"},
                             ensure_ascii=False)
        payload = self.payload()
        payload.update(contractVersion="1.1", kind="HANDOVER", promptVersion="handover-v1", targetTaskRef="target-task")
        payload["sources"].append({"ref": "target-task", "type": "TASK", "version": "7", "headVersion": "7",
                                   "content": content, "sha256": sha256(content.encode("utf-8")).hexdigest()})
        return payload

    def handover_evidence_payload(self):
        payload = self.handover_payload()
        payload.update(contractVersion="1.2", promptVersion="handover-v2")
        comment = "成员反馈：**重复邀请**仍需复核。"
        activity = '{"eventType":"TASK_STARTED","occurredAt":"2026-11-28T01:02:03.456789Z"}'
        payload["sources"].extend([
            {"ref": "selected-comment", "type": "COMMENT", "version": "800", "headVersion": "802",
             "content": comment, "sha256": sha256(comment.encode("utf-8")).hexdigest()},
            {"ref": "selected-activity", "type": "ACTIVITY", "version": "901", "headVersion": "901",
             "content": activity, "sha256": sha256(activity.encode("utf-8")).hexdigest()},
        ])
        return payload

    def assert_error(self, result, expected_status, expected_code, *, contract_version="1.0"):
        status, body = result
        self.assertEqual(status, expected_status)
        self.assertEqual(body["contractVersion"], contract_version)
        self.assertEqual(body["error"]["code"], expected_code)
        self.assertIn("retryable", body["error"])
        self.assertIn("outcomeUnknown", body["error"])
        return body


class ServiceContractTests(UvicornContractCase):
    def test_both_endpoints_require_service_identity(self):
        self.assert_error(self.request("GET", "/internal/health", token=None), 401, "SERVICE_UNAUTHORIZED")
        self.assert_error(self.request("POST", GENERATE_PATH, self.payload(), token="wrong"),
                          401, "SERVICE_UNAUTHORIZED")
        self.assertEqual(self.request("GET", "/internal/health"), (200, {
            "status": "UP", "contractVersions": ["1.0", "1.1", "1.2"],
            "promptVersions": ["task-breakdown-v1", "handover-v1", "handover-v2"],
        }))

    def test_returns_complete_parent_child_result_with_selected_source(self):
        payload = self.payload()
        status, response = self.request("POST", GENERATE_PATH, payload)
        self.assertEqual(status, 200)
        for key in ("contractVersion", "generationId", "attemptId", "modelProfile", "promptVersion"):
            self.assertEqual(response[key], payload[key])
        self.assertEqual(response["modelId"], "fixed-task-breakdown")
        self.assertEqual(response["usage"], {"inputTokens": None, "outputTokens": None})
        self.assertEqual(response["result"]["kind"], "TASK_BREAKDOWN")
        parent, child = response["result"]["tasks"]
        self.assertIsNone(parent["parentProposalKey"])
        self.assertEqual(child["parentProposalKey"], parent["proposalKey"])
        self.assertEqual(parent["sourceRefs"], ["picked-document"])
        self.assertEqual(child["sourceRefs"], ["picked-document"])
        self.assertEqual(response["result"]["warnings"][0]["code"], "FIXED_DEMO")

    def test_rejects_invalid_hash_and_duplicate_source_ref(self):
        payload = self.payload()
        payload["sources"][0]["sha256"] = "0" * 64
        body = self.assert_error(self.request("POST", GENERATE_PATH, payload), 422, "INVALID_INPUT")
        self.assertEqual(body["attemptId"], payload["attemptId"])
        payload = self.payload()
        payload["sources"].append(payload["sources"][0].copy())
        self.assert_error(self.request("POST", GENERATE_PATH, payload), 422, "INVALID_INPUT")

    def test_rejects_unsupported_contract_prompt_and_profile(self):
        for field, value, code in (
            ("contractVersion", "2.0", "UNSUPPORTED_CONTRACT"),
            ("kind", "HANDOVER", "UNSUPPORTED_PROMPT"),
            ("promptVersion", "unknown", "UNSUPPORTED_PROMPT"),
            ("modelProfile", "unknown", "INVALID_PROFILE"),
            ("targetTaskRef", "picked-document", "INVALID_INPUT"),
        ):
            with self.subTest(field=field):
                payload = self.payload()
                payload[field] = value
                self.assert_error(self.request("POST", GENERATE_PATH, payload), 422, code)

    def test_rejects_expired_or_timezone_free_deadline(self):
        payload = self.payload()
        payload["deadlineAt"] = (datetime.now(timezone.utc) - timedelta(seconds=1)).isoformat()
        body = self.assert_error(self.request("POST", GENERATE_PATH, payload), 504, "DEADLINE_EXCEEDED")
        self.assertTrue(body["error"]["retryable"])
        self.assertFalse(body["error"]["outcomeUnknown"])
        payload["deadlineAt"] = "2030-01-01T00:00:00"
        self.assert_error(self.request("POST", GENERATE_PATH, payload), 422, "INVALID_INPUT")

    def test_rejects_a_second_receive_of_same_attempt(self):
        payload = self.payload()
        self.assertEqual(self.request("POST", GENERATE_PATH, payload)[0], 200)
        payload["instructions"] = "换了请求内容"
        self.assert_error(self.request("POST", GENERATE_PATH, payload), 409, "DUPLICATE_ATTEMPT")

    def test_rejects_invalid_schema_and_media_type_without_echoing_content(self):
        payload = self.payload()
        payload["unexpected"] = "do-not-echo-input"
        body = self.assert_error(self.request("POST", GENERATE_PATH, payload), 422, "INVALID_INPUT")
        self.assertEqual(body["attemptId"], payload["attemptId"])
        self.assertNotIn(payload["unexpected"], json.dumps(body))
        self.assert_error(self.request("POST", GENERATE_PATH, b"{broken"), 422, "INVALID_INPUT")
        self.assert_error(self.request("POST", GENERATE_PATH, self.payload(), content_type="text/plain"),
                          400, "INVALID_INPUT")

    def test_limits_text_size_and_wire_bytes(self):
        payload = self.payload()
        content = "邀" * 60_000
        payload["sources"][0]["content"] = content
        payload["sources"][0]["sha256"] = sha256(content.encode("utf-8")).hexdigest()
        self.assert_error(self.request("POST", GENERATE_PATH, payload), 413, "INPUT_TOO_LARGE")
        self.assert_error(self.request("POST", GENERATE_PATH, b" " * (1024 * 1024 + 1)), 413, "INPUT_TOO_LARGE")

    def test_handover_fixed_result_cites_captured_goal_and_leaves_other_records_empty(self):
        payload = self.handover_payload()
        status, response = self.request("POST", GENERATE_PATH, payload)
        self.assertEqual(status, 200)
        for key in ("contractVersion", "generationId", "attemptId", "modelProfile", "promptVersion"):
            self.assertEqual(response[key], payload[key])
        self.assertEqual(response["modelId"], "fixed-handover")
        self.assertEqual(response["usage"], {"inputTokens": None, "outputTokens": None})
        result = response["result"]
        self.assertEqual(result["kind"], "HANDOVER")
        self.assertEqual(result["title"], "团队邀请接手说明")
        sections = {section["type"]: section["points"] for section in result["sections"]}
        self.assertEqual(list(sections), ["GOAL", "DECISIONS", "PROGRESS", "BLOCKERS", "QUESTIONS"])
        self.assertEqual(sections["GOAL"], [
            {"text": "负责人可邀请已有空间成员加入项目", "basis": "RECORD", "sourceRefs": ["target-task"]},
        ])
        for section in ("DECISIONS", "PROGRESS", "BLOCKERS"):
            self.assertEqual(sections[section], [])
        self.assertEqual(sections["QUESTIONS"][0]["basis"], "INFERENCE")
        self.assertEqual(sections["QUESTIONS"][0]["sourceRefs"], [])
        self.assertEqual(result["warnings"][0]["code"], "FIXED_DEMO")

    def test_handover_accepts_target_only_and_does_not_invent_missing_goal(self):
        payload = self.handover_payload()
        payload["sources"] = [payload["sources"][-1]]
        content = r'{"title":"团队邀请","goal":"\ud800"}'
        payload["sources"][0].update(content=content, sha256=sha256(content.encode("utf-8")).hexdigest())
        status, response = self.request("POST", GENERATE_PATH, payload)
        self.assertEqual(status, 200)
        self.assertEqual(response["result"]["title"], "团队邀请接手说明")
        self.assertEqual(response["result"]["sections"][0]["points"], [])

    def test_contract_versions_do_not_accept_each_others_kind_or_prompt(self):
        payload = self.handover_payload()
        payload["contractVersion"] = "1.0"
        self.assert_error(self.request("POST", GENERATE_PATH, payload), 422, "UNSUPPORTED_PROMPT")
        payload = self.payload()
        payload["contractVersion"] = "1.1"
        self.assert_error(self.request("POST", GENERATE_PATH, payload), 422, "UNSUPPORTED_PROMPT", contract_version="1.1")
        payload = self.handover_payload()
        payload.update(contractVersion="1.0", kind="TASK_BREAKDOWN", promptVersion="task-breakdown-v1", targetTaskRef=None)
        self.assert_error(self.request("POST", GENERATE_PATH, payload), 422, "INVALID_INPUT")

    def test_handover_rejects_wrong_sources_and_uses_recognized_error_envelope(self):
        for label, mutate in {
            "target-null": lambda payload: payload.update(targetTaskRef=None),
            "target-is-document": lambda payload: payload.update(targetTaskRef="picked-document"),
            "no-task": lambda payload: payload["sources"].pop(),
            "two-tasks": lambda payload: payload["sources"].append({**payload["sources"][-1], "ref": "extra-task"}),
            "invalid-task-version": lambda payload: payload["sources"][-1].update(version="0"),
            "non-numeric-head-version": lambda payload: payload["sources"][-1].update(headVersion="three"),
            "invalid-task-sha": lambda payload: payload["sources"][-1].update(sha256="0" * 64),
            "contract-schema-error": lambda payload: payload["sources"][-1].update(headVersion=7),
            "too-many-documents": lambda payload: payload["sources"].extend(
                {**payload["sources"][0], "ref": f"doc-{i}"} for i in range(19)),
        }.items():
            with self.subTest(label=label):
                payload = self.handover_payload()
                mutate(payload)
                body = self.assert_error(self.request("POST", GENERATE_PATH, payload), 422, "INVALID_INPUT",
                                         contract_version="1.1")
                self.assertEqual(body["attemptId"], payload["attemptId"])
                self.assertEqual(body["generationId"], payload["generationId"])

    def test_handover_v2_cites_activity_as_record_and_comment_as_statement(self):
        payload = self.handover_evidence_payload()
        status, response = self.request("POST", GENERATE_PATH, payload)
        self.assertEqual(status, 200)
        self.assertEqual(response["contractVersion"], "1.2")
        self.assertEqual(response["promptVersion"], "handover-v2")
        self.assertEqual(response["modelId"], "fixed-handover")
        result = response["result"]
        self.assertEqual(set(result), {"kind", "title", "sections", "warnings"})
        sections = {section["type"]: section["points"] for section in result["sections"]}
        self.assertEqual(sections["GOAL"][0]["sourceRefs"], ["target-task"])
        self.assertEqual(sections["PROGRESS"], [
            {"text": "活动记录 TASK_STARTED，发生于 2026-11-28T01:02:03.456789Z。",
             "basis": "RECORD", "sourceRefs": ["selected-activity"]},
        ])
        self.assertEqual(sections["QUESTIONS"][1]["basis"], "STATEMENT")
        self.assertEqual(sections["QUESTIONS"][1]["sourceRefs"], ["selected-comment"])
        self.assertNotIn(payload["sources"][-2]["content"], sections["QUESTIONS"][1]["text"])

    def test_handover_v2_sources_remain_optional_and_share_the_twenty_source_limit(self):
        payload = self.handover_evidence_payload()
        payload["sources"] = [payload["sources"][1]]
        status, response = self.request("POST", GENERATE_PATH, payload)
        self.assertEqual(status, 200)
        self.assertEqual(response["result"]["sections"][2]["points"], [])
        self.assertEqual(len(response["result"]["sections"][4]["points"]), 1)

        for extra, status in ((16, 200), (17, 422)):
            with self.subTest(extra=extra):
                payload = self.handover_evidence_payload()
                payload["sources"].extend({**payload["sources"][0], "ref": f"doc-{i}"} for i in range(extra))
                current = self.request("POST", GENERATE_PATH, payload)
                self.assertEqual(current[0], status)
                if status != 200:
                    self.assert_error(current, 422, "INVALID_INPUT", contract_version="1.2")

    def test_additional_sources_and_prompt_versions_are_scoped_to_handover_v2(self):
        for contract, prompt, expected in (
            ("1.1", "handover-v1", "INVALID_INPUT"),
            ("1.1", "handover-v2", "UNSUPPORTED_PROMPT"),
            ("1.2", "handover-v1", "UNSUPPORTED_PROMPT"),
        ):
            with self.subTest(contract=contract, prompt=prompt):
                payload = self.handover_evidence_payload()
                payload.update(contractVersion=contract, promptVersion=prompt)
                self.assert_error(self.request("POST", GENERATE_PATH, payload), 422, expected, contract_version=contract)
        for source in self.handover_evidence_payload()["sources"][-2:]:
            payload = self.payload()
            payload["sources"].append(source)
            self.assert_error(self.request("POST", GENERATE_PATH, payload), 422, "INVALID_INPUT")

    def test_handover_v2_validates_additional_versions_body_and_hash(self):
        for source_index, field, value in (
            (-2, "version", "01"),
            (-2, "headVersion", "9223372036854775808"),
            (-2, "sha256", "0" * 64),
            (-1, "version", "900"),
            (-1, "headVersion", 901),
            (-1, "content", "provider-private-details"),
            (-1, "content", '{"eventType":"TASK_STARTED","occurredAt":"2026-11-28T01:02:03"}'),
            (-1, "content", '{"eventType":"TASK_STARTED","occurredAt":"2026-11-28T01:02:03Z","payload":"provider-private-details"}'),
            (-1, "content", '{"eventType":"TASK_STARTED"}'),
        ):
            with self.subTest(source_index=source_index, field=field, value=value):
                payload = self.handover_evidence_payload()
                source = payload["sources"][source_index]
                source[field] = value
                if field == "content":
                    source["sha256"] = sha256(value.encode("utf-8")).hexdigest()
                body = self.assert_error(self.request("POST", GENERATE_PATH, payload), 422, "INVALID_INPUT",
                                         contract_version="1.2")
                self.assertEqual(body["attemptId"], payload["attemptId"])
                self.assertNotIn("provider-private-details", json.dumps(body))


if __name__ == "__main__":
    unittest.main()
