package vn.rikkei.libra.loan;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.rikkei.libra.book.Book;
import vn.rikkei.libra.book.BookRepository;
import vn.rikkei.libra.common.BadRequestException;
import vn.rikkei.libra.common.BusinessException;
import vn.rikkei.libra.common.ResourceNotFoundException;

@Service
@Transactional
public class LoanService {

    /** Mỗi lượt mượn được giữ sách 14 ngày. */
    public static final int LOAN_DAYS = 14;
    /** Mỗi lần gia hạn cộng thêm 7 ngày, tối đa 2 lần. */
    public static final int RENEW_DAYS = 7;
    public static final int MAX_RENEW_COUNT = 2;
    public static final long DAILY_LATE_FEE = 5_000L;

    private final LoanRepository loanRepository;
    private final BookRepository bookRepository;

    public LoanService(LoanRepository loanRepository, BookRepository bookRepository) {
        this.loanRepository = loanRepository;
        this.bookRepository = bookRepository;
    }

    public LoanResponse borrow(CreateLoanRequest req) {
        Book book = bookRepository.findById(req.bookId())
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy sách id=" + req.bookId()));
        if (book.getAvailableCopies() <= 0) {
            throw new BusinessException(HttpStatus.CONFLICT, "NO_COPY_AVAILABLE", "Sách đã được mượn hết");
        }
        book.setAvailableCopies(book.getAvailableCopies() - 1);
        Loan loan = new Loan();
        loan.setBook(book);
        loan.setReaderEmail(req.readerEmail().trim().toLowerCase());
        LocalDate today = LocalDate.now();
        loan.setBorrowedAt(today);
        loan.setDueDate(today.plusDays(LOAN_DAYS));
        return LoanResponse.from(loanRepository.save(loan));
    }

    public LoanResponse returnBook(Long loanId) {
        Loan loan = loanRepository.findById(loanId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy lượt mượn id=" + loanId));
        if (loan.getReturnedAt() != null) {
            throw new BusinessException(HttpStatus.CONFLICT, "ALREADY_RETURNED", "Lượt mượn này đã trả sách");
        }
        loan.setReturnedAt(LocalDate.now());
        Book book = loan.getBook();
        book.setAvailableCopies(book.getAvailableCopies() + 1);
        return LoanResponse.from(loan);
    }

    public LoanResponse renew(Long loanId) {
        Loan loan = loanRepository.findById(loanId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy lượt mượn id=" + loanId));
        if (loan.getReturnedAt() != null) {
            throw new BusinessException(HttpStatus.CONFLICT, "ALREADY_RETURNED", "Lượt mượn này đã trả sách");
        }
        LocalDate today = LocalDate.now();
        if (loan.getDueDate().isBefore(today)) {
            throw new BusinessException(HttpStatus.CONFLICT, "OVERDUE", "Lượt mượn đã quá hạn, không thể gia hạn");
        }
        int currentRenew = loan.getRenewCount() == null ? 0 : loan.getRenewCount();
        if (currentRenew >= MAX_RENEW_COUNT) {
            throw new BusinessException(HttpStatus.CONFLICT, "RENEW_LIMIT", "Lượt mượn đã đạt số lần gia hạn tối đa");
        }
        loan.setDueDate(loan.getDueDate().plusDays(RENEW_DAYS));
        loan.setRenewCount(currentRenew + 1);
        return LoanResponse.from(loan);
    }

    @Transactional(readOnly = true)
    public List<ReaderLoanResponse> getReaderLoans(String email, String statusParam) {
        LoanStatus filter = parseStatus(statusParam);
        if (email == null || email.isBlank()) {
            throw new BadRequestException("Email bạn đọc không hợp lệ");
        }
        LocalDate today = LocalDate.now();
        return loanRepository.findAllWithBookByReaderEmail(email.trim()).stream()
                .map(loan -> toReaderLoanResponse(loan, today))
                .filter(item -> filter == null || item.status().equals(filter.name()))
                .toList();
    }

    private LoanStatus parseStatus(String statusParam) {
        if (statusParam == null || statusParam.isBlank()) {
            return null;
        }
        try {
            return LoanStatus.valueOf(statusParam.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new BadRequestException("status phải là RETURNED, OVERDUE hoặc ACTIVE");
        }
    }

    private ReaderLoanResponse toReaderLoanResponse(Loan loan, LocalDate today) {
        LoanStatus status = computeStatus(loan, today);
        long overdueDays = computeOverdueDays(loan, status, today);
        long lateFee = overdueDays * DAILY_LATE_FEE;
        return new ReaderLoanResponse(
                loan.getId(),
                loan.getBook().getId(),
                loan.getBook().getTitle(),
                loan.getBorrowedAt(),
                loan.getDueDate(),
                loan.getReturnedAt(),
                loan.getRenewCount(),
                status.name(),
                overdueDays,
                lateFee);
    }

    private LoanStatus computeStatus(Loan loan, LocalDate today) {
        if (loan.getReturnedAt() != null) {
            return LoanStatus.RETURNED;
        }
        if (loan.getDueDate().isBefore(today)) {
            return LoanStatus.OVERDUE;
        }
        return LoanStatus.ACTIVE;
    }

    private long computeOverdueDays(Loan loan, LoanStatus status, LocalDate today) {
        return switch (status) {
            case OVERDUE -> ChronoUnit.DAYS.between(loan.getDueDate(), today);
            case RETURNED -> Math.max(0L, ChronoUnit.DAYS.between(loan.getDueDate(), loan.getReturnedAt()));
            case ACTIVE -> 0L;
        };
    }
}
