package vn.rikkei.libra.ai;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import vn.rikkei.libra.common.BusinessException;

/** Gọi API Chat Completions kiểu OpenAI qua java.net.http, có timeout và retry khi gặp 429. */
@Component
public class LlmClient {

    private static final Logger log = LoggerFactory.getLogger(LlmClient.class);
    private static final long MAX_RETRY_AFTER_MS = 3_000L;
    private static final long DEFAULT_RETRY_AFTER_MS = 1_000L;

    private final String baseUrl;
    private final String apiKey;
    private final String model;
    private final int timeoutSeconds;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public LlmClient(
            @Value("${llm.base-url}") String baseUrl,
            @Value("${llm.api-key:}") String apiKey,
            @Value("${llm.model}") String model,
            @Value("${llm.timeout-seconds:20}") int timeoutSeconds,
            ObjectMapper objectMapper) {
        this.baseUrl = normalizeBaseUrl(baseUrl);
        this.apiKey = apiKey == null ? "" : apiKey;
        this.model = model;
        this.timeoutSeconds = Math.max(1, timeoutSeconds);
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(this.timeoutSeconds))
                .build();
    }

    public String getModel() {
        return model;
    }

    /**
     * Gửi tin nhắn system + user tới /chat/completions và trả về nội dung choices[0].message.content.
     * Trả về null nếu phản hồi HTTP 200 nhưng thiếu nội dung văn bản hợp lệ.
     */
    public String chatCompletion(String systemPrompt, String userPrompt) {
        HttpRequest request = buildRequest(systemPrompt, userPrompt);
        HttpResponse<String> response = sendOnce(request);
        if (response.statusCode() == 429) {
            sleepRetryAfter(response.headers().firstValue("Retry-After").orElse(null));
            response = sendOnce(request);
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            log.warn("Dịch vụ LLM trả về mã HTTP {}", response.statusCode());
            throw new BusinessException(HttpStatus.SERVICE_UNAVAILABLE,
                    "AI_UNAVAILABLE", "Dịch vụ AI tạm thời không khả dụng");
        }
        return extractAssistantContent(response.body());
    }

    private HttpRequest buildRequest(String systemPrompt, String userPrompt) {
        try {
            Map<String, Object> body = Map.of(
                    "model", model,
                    "temperature", 0.2,
                    "response_format", Map.of("type", "json_object"),
                    "messages", List.of(
                            Map.of("role", "system", "content", systemPrompt),
                            Map.of("role", "user", "content", userPrompt)));
            String json = objectMapper.writeValueAsString(body);
            return HttpRequest.newBuilder(URI.create(baseUrl + "/chat/completions"))
                    .timeout(Duration.ofSeconds(timeoutSeconds))
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                    .build();
        } catch (IllegalArgumentException | JsonProcessingException ex) {
            log.warn("Không thể tạo yêu cầu tới LLM: {}", ex.getMessage());
            throw new BusinessException(HttpStatus.SERVICE_UNAVAILABLE,
                    "AI_UNAVAILABLE", "Cấu hình dịch vụ AI không hợp lệ");
        }
    }

    private HttpResponse<String> sendOnce(HttpRequest request) {
        try {
            return httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (HttpTimeoutException ex) {
            log.warn("Quá thời gian chờ LLM ({}s)", timeoutSeconds);
            throw new BusinessException(HttpStatus.SERVICE_UNAVAILABLE,
                    "AI_UNAVAILABLE", "Dịch vụ AI phản hồi quá thời gian");
        } catch (IOException ex) {
            log.warn("Lỗi kết nối dịch vụ LLM: {}", ex.getClass().getSimpleName());
            throw new BusinessException(HttpStatus.SERVICE_UNAVAILABLE,
                    "AI_UNAVAILABLE", "Không kết nối được tới dịch vụ AI");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new BusinessException(HttpStatus.SERVICE_UNAVAILABLE,
                    "AI_UNAVAILABLE", "Yêu cầu tới dịch vụ AI bị gián đoạn");
        }
    }

    private String extractAssistantContent(String responseBody) {
        if (responseBody == null || responseBody.isBlank()) {
            return null;
        }
        try {
            JsonNode root = objectMapper.readTree(responseBody);
            JsonNode contentNode = root.path("choices").path(0).path("message").path("content");
            return contentNode.isTextual() ? contentNode.asText() : null;
        } catch (JsonProcessingException ex) {
            return null;
        }
    }

    private void sleepRetryAfter(String retryAfter) {
        long millis = parseRetryAfterMillis(retryAfter);
        if (millis <= 0) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new BusinessException(HttpStatus.SERVICE_UNAVAILABLE,
                    "AI_UNAVAILABLE", "Yêu cầu tới dịch vụ AI bị gián đoạn");
        }
    }

    static long parseRetryAfterMillis(String retryAfter) {
        if (retryAfter == null || retryAfter.isBlank()) {
            return DEFAULT_RETRY_AFTER_MS;
        }
        String trimmed = retryAfter.trim();
        try {
            double seconds = Double.parseDouble(trimmed);
            if (seconds <= 0) {
                return 0L;
            }
            return Math.min(Math.round(seconds * 1_000L), MAX_RETRY_AFTER_MS);
        } catch (NumberFormatException ignored) {
            try {
                Instant target = ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
                long millis = Duration.between(Instant.now(), target).toMillis();
                if (millis <= 0) {
                    return 0L;
                }
                return Math.min(millis, MAX_RETRY_AFTER_MS);
            } catch (DateTimeParseException ignoredDate) {
                return DEFAULT_RETRY_AFTER_MS;
            }
        }
    }

    private static String normalizeBaseUrl(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }
}
