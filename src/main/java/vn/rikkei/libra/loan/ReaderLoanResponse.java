package vn.rikkei.libra.loan;

import java.time.LocalDate;

/** Thông tin lượt mượn của một bạn đọc kèm trạng thái và phí trễ hạn. */
public record ReaderLoanResponse(
        Long id,
        Long bookId,
        String bookTitle,
        LocalDate borrowedAt,
        LocalDate dueDate,
        LocalDate returnedAt,
        Integer renewCount,
        String status,
        long overdueDays,
        long lateFee) {
}
