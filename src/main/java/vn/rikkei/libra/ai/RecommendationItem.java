package vn.rikkei.libra.ai;

/** Một cuốn sách được gợi ý trả về cho bạn đọc. */
public record RecommendationItem(Long bookId, String title, String author, String reason) {
}
