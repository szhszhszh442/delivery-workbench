package io.projectforjob.businessapi.task;

import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import io.projectforjob.businessapi.task.AiData.GeneratorOutput;
import io.projectforjob.businessapi.task.AiData.WireRequest;

@Component
class AiClient {

    private static final String ENDPOINT = "/internal/v1/generations:generate";
    private static final Set<String> PYTHON_ERRORS = Set.of("INVALID_INPUT", "UNSUPPORTED_CONTRACT", "UNSUPPORTED_PROMPT",
            "INVALID_PROFILE", "INPUT_TOO_LARGE", "MODEL_RATE_LIMITED", "MODEL_UNAVAILABLE", "INVALID_MODEL_OUTPUT",
            "DUPLICATE_ATTEMPT", "MODEL_TIMEOUT", "DEADLINE_EXCEEDED", "SERVICE_UNAUTHORIZED");

    private final ObjectMapper json;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final URI endpoint;
    private final String secret;
    private final Duration timeLimit;

    AiClient(ObjectMapper json, @Value("${workbench.ai.base-url:}") String baseUrl,
            @Value("${workbench.ai.service-secret:}") String secret,
            @Value("${workbench.ai.timeout-seconds:30}") int timeoutSeconds) {
        this.json = json;
        this.endpoint = endpoint(baseUrl);
        this.secret = secret;
        this.timeLimit = Duration.ofSeconds(Math.clamp(timeoutSeconds, 1, 120));
    }

    boolean enabled() {
        return endpoint != null && !secret.isBlank();
    }

    Duration timeLimit() {
        return timeLimit;
    }

    private static URI endpoint(String baseUrl) {
        try {
            var base = URI.create(baseUrl);
            if (base.getHost() != null && base.getUserInfo() == null
                    && ("http".equals(base.getScheme()) || "https".equals(base.getScheme()))) {
                return base.resolve(ENDPOINT);
            }
        } catch (IllegalArgumentException malformed) {
            // A malformed optional generator endpoint leaves manual workflows available.
        }
        return null;
    }

    Result generate(WireRequest request, Duration remaining) {
        if (!enabled()) {
            return Result.failure("FAILED", "AI_UNAVAILABLE", "草案服务未配置");
        }
        if (remaining.isZero() || remaining.isNegative()) {
            return Result.failure("TIMED_OUT", "DEADLINE_EXCEEDED", "草案请求已超时");
        }
        var body = json.writeValueAsBytes(request);
        if (body.length > AiInput.MAX_WIRE_BYTES) {
            return Result.failure("FAILED", "INPUT_TOO_LARGE", "请选择更少的来源内容");
        }
        var http = HttpRequest.newBuilder(endpoint).timeout(remaining)
                .header("Authorization", "Bearer " + secret).header("Content-Type", "application/json")
                .header("X-Request-Id", "ai-attempt-" + request.attemptId())
                .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
        var pending = client.sendAsync(http, info -> new BoundedBody());
        try {
            var response = pending.get(Math.max(1, remaining.toMillis()), TimeUnit.MILLISECONDS);
            if (response.statusCode() != 200) {
                return error(response);
            }
            var content = new String(response.body(), StandardCharsets.UTF_8);
            if (content.codePointCount(0, content.length()) > AiInput.MAX_CONTENT) {
                return invalidOutput();
            }
            try {
                return Result.success(AiInput.generated(json.readTree(response.body()), request));
            } catch (RuntimeException invalid) {
                return invalidOutput();
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return unknown();
        } catch (TimeoutException timeout) {
            return unknown();
        } catch (ExecutionException failure) {
            var cause = failure.getCause();
            if (cause instanceof HttpConnectTimeoutException || cause instanceof ConnectException) {
                return Result.failure("FAILED", "MODEL_UNAVAILABLE", "无法连接草案服务，可以重试");
            }
            if (cause instanceof IllegalArgumentException) {
                return invalidOutput();
            }
            return unknown();
        } finally {
            pending.cancel(true);
        }
    }

    private Result error(HttpResponse<byte[]> response) {
        String code;
        boolean outcomeUnknown;
        try {
            var error = json.readTree(response.body()).path("error");
            code = error.path("code").asString("");
            var unknown = error.path("outcomeUnknown");
            outcomeUnknown = unknown.isBoolean() && unknown.asBoolean();
        } catch (RuntimeException malformed) {
            return Result.failure("FAILED", "MODEL_UNAVAILABLE", "草案服务未返回有效结果");
        }
        if ("MODEL_TIMEOUT".equals(code) || "DEADLINE_EXCEEDED".equals(code)) {
            return Result.failure("TIMED_OUT", code, "草案服务处理超时，可以重新生成");
        }
        if ("DUPLICATE_ATTEMPT".equals(code) || outcomeUnknown) {
            return unknown();
        }
        return Result.failure("FAILED", PYTHON_ERRORS.contains(code) ? code : "MODEL_UNAVAILABLE",
                "草案生成失败，请核对来源或稍后重试");
    }

    private static Result invalidOutput() {
        return Result.failure("FAILED", "INVALID_MODEL_OUTPUT", "草案服务返回的内容不符合约定");
    }

    private static Result unknown() {
        return Result.failure("OUTCOME_UNKNOWN", "OUTCOME_UNKNOWN", "尚未取得草案服务的结果，可以重新生成");
    }

    record Result(String status, String code, String message, GeneratorOutput output) {
        static Result success(GeneratorOutput output) {
            return new Result("SUCCEEDED", null, null, output);
        }

        static Result failure(String status, String code, String message) {
            return new Result(status, code, message, null);
        }
    }

    private static final class BoundedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final HttpResponse.BodySubscriber<byte[]> body = HttpResponse.BodySubscribers.ofByteArray();
        private Flow.Subscription subscription;
        private long bytes;

        @Override public CompletionStage<byte[]> getBody() { return body.getBody(); }

        @Override public void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            body.onSubscribe(subscription);
        }

        @Override public void onNext(List<ByteBuffer> buffers) {
            for (var buffer : buffers) {
                bytes += buffer.remaining();
            }
            if (bytes > AiInput.MAX_WIRE_BYTES) {
                subscription.cancel();
                body.onError(new IllegalArgumentException("Generator response exceeds the size limit"));
            } else {
                body.onNext(buffers);
            }
        }

        @Override public void onError(Throwable failure) { body.onError(failure); }
        @Override public void onComplete() { body.onComplete(); }
    }
}
