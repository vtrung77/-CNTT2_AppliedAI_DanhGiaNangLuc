package vn.rikkei.libra.ai;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** Làm sạch và trích xuất JSON gợi ý sách từ văn bản mô hình ngôn ngữ trả về. */
@Component
public class RecommendationOutputParser {

    private static final Pattern CODE_FENCE_PATTERN =
            Pattern.compile("```(?:json)?\\s*([\\s\\S]*?)```", Pattern.CASE_INSENSITIVE);

    private final ObjectMapper objectMapper;

    public RecommendationOutputParser(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public record RawRecommendation(Long bookId, String reason) {
    }

    public static class InvalidOutputException extends RuntimeException {
        public InvalidOutputException(String message) {
            super(message);
        }
    }

    /**
     * Đọc nội dung mô hình trả về (hỗ trợ bọc markdown ```json hoặc chữ thừa trước/sau).
     * Ném InvalidOutputException nếu không trích xuất được đúng cấu trúc {"recommendations": [...]}.
     */
    public List<RawRecommendation> parse(String content) {
        if (content == null || content.isBlank()) {
            throw new InvalidOutputException("Nội dung AI trả về trống");
        }
        JsonNode root = tryParseFromCandidates(content);
        if (root == null || !root.isObject() || !root.path("recommendations").isArray()) {
            throw new InvalidOutputException("Thiếu mảng recommendations hợp lệ");
        }
        List<RawRecommendation> result = new ArrayList<>();
        for (JsonNode item : root.get("recommendations")) {
            if (!item.isObject()) {
                throw new InvalidOutputException("Phần tử recommendations không phải đối tượng JSON");
            }
            Long bookId = extractBookId(item.get("bookId"));
            String reason = extractReason(item.get("reason"));
            result.add(new RawRecommendation(bookId, reason));
        }
        return result;
    }

    private JsonNode tryParseFromCandidates(String content) {
        Matcher matcher = CODE_FENCE_PATTERN.matcher(content);
        while (matcher.find()) {
            JsonNode parsed = parseFirstValidObject(matcher.group(1));
            if (parsed != null) {
                return parsed;
            }
        }
        return parseFirstValidObject(content);
    }

    private JsonNode parseFirstValidObject(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        int idx = 0;
        while (idx < text.length()) {
            int start = text.indexOf('{', idx);
            if (start < 0) {
                return null;
            }
            String slice = extractBalancedJsonObject(text, start);
            if (slice != null) {
                try {
                    JsonNode node = objectMapper.readTree(slice);
                    if (node.isObject() && node.has("recommendations")) {
                        return node;
                    }
                } catch (JsonProcessingException ignored) {
                    // Thử vị trí '{' tiếp theo nếu đoạn hiện tại không phải JSON hợp lệ.
                }
            }
            idx = start + 1;
        }
        return null;
    }

    private static String extractBalancedJsonObject(String text, int startIndex) {
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = startIndex; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (ch == '\\') {
                    escaped = true;
                } else if (ch == '"') {
                    inString = false;
                }
                continue;
            }
            if (ch == '"') {
                inString = true;
            } else if (ch == '{') {
                depth++;
            } else if (ch == '}') {
                depth--;
                if (depth == 0) {
                    return text.substring(startIndex, i + 1);
                }
            }
        }
        return null;
    }

    private static Long extractBookId(JsonNode idNode) {
        if (idNode == null || idNode.isNull()) {
            return null;
        }
        if (idNode.isIntegralNumber() && idNode.canConvertToLong()) {
            return idNode.asLong();
        }
        if (idNode.isTextual()) {
            String raw = idNode.asText().trim();
            if (!raw.isEmpty()) {
                try {
                    return Long.parseLong(raw);
                } catch (NumberFormatException ignored) {
                    return null;
                }
            }
        }
        return null;
    }

    private static String extractReason(JsonNode reasonNode) {
        if (reasonNode == null || reasonNode.isNull() || reasonNode.isMissingNode()) {
            return "";
        }
        return reasonNode.asText("").trim();
    }
}
