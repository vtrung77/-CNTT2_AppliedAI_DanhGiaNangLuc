package vn.rikkei.libra;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import vn.rikkei.libra.book.Book;
import vn.rikkei.libra.book.BookRepository;
import vn.rikkei.libra.loan.Loan;
import vn.rikkei.libra.loan.LoanRepository;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class LibraryFeaturesTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private BookRepository bookRepository;

    @Autowired
    private LoanRepository loanRepository;

    @Test
    void timSachTheoTenVaTacGiaKhongPhanBietHoaThuong() throws Exception {
        mvc.perform(get("/api/books").param("keyword", "holmes"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(1)))
                .andExpect(jsonPath("$.content[0].title").value("Sherlock Holmes Toàn Tập"));

        mvc.perform(get("/api/books").param("keyword", "HAWKING"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(2)))
                .andExpect(jsonPath("$.content[0].id").value(3))
                .andExpect(jsonPath("$.content[1].id").value(7));
    }

    @Test
    void muonVaTraSachCapNhatHanVaSoBanDung() throws Exception {
        LocalDate today = LocalDate.now();
        mvc.perform(post("/api/loans")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookId\":1,\"readerEmail\":\"sv@rikkei.vn\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.borrowedAt").value(today.toString()))
                .andExpect(jsonPath("$.dueDate").value(today.plusDays(14).toString()));

        mvc.perform(get("/api/books/1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availableCopies").value(2));

        mvc.perform(post("/api/loans/1/return"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.returnedAt").value(today.toString()));

        mvc.perform(get("/api/books/1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availableCopies").value(3));
    }

    @Test
    void giaHanThanhCongToiDaHaiLanVaChanLanThuBa() throws Exception {
        LocalDate initialDue = LocalDate.now().plusDays(9);

        mvc.perform(post("/api/loans/1/renew"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dueDate").value(initialDue.plusDays(7).toString()))
                .andExpect(jsonPath("$.renewCount").value(1));

        mvc.perform(post("/api/loans/1/renew"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dueDate").value(initialDue.plusDays(14).toString()))
                .andExpect(jsonPath("$.renewCount").value(2));

        mvc.perform(post("/api/loans/1/renew"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("RENEW_LIMIT"));
    }

    @Test
    void giaHanChoPhepHanHomNayVaChanCacTruongHopLoi() throws Exception {
        mvc.perform(post("/api/loans/9999/renew"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("NOT_FOUND"));

        mvc.perform(post("/api/loans/3/renew"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("ALREADY_RETURNED"));

        mvc.perform(post("/api/loans/2/renew"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("OVERDUE"));

        Book book = bookRepository.findById(5L).orElseThrow();
        Loan dueTodayLoan = new Loan();
        dueTodayLoan.setBook(book);
        dueTodayLoan.setReaderEmail("homnay@example.com");
        dueTodayLoan.setBorrowedAt(LocalDate.now().minusDays(14));
        dueTodayLoan.setDueDate(LocalDate.now());
        dueTodayLoan.setRenewCount(0);
        dueTodayLoan = loanRepository.saveAndFlush(dueTodayLoan);

        mvc.perform(post("/api/loans/" + dueTodayLoan.getId() + "/renew"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dueDate").value(LocalDate.now().plusDays(7).toString()))
                .andExpect(jsonPath("$.renewCount").value(1));
    }

    @Test
    void traCuuLuotMuonBanDocSapXepLocStatusVaTinhPhiDung() throws Exception {
        // an.nguyen@example.com có id=2 (OVERDUE 6 ngày) và id=1 (ACTIVE)
        mvc.perform(get("/api/readers/an.nguyen@example.com/loans"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].id").value(2))
                .andExpect(jsonPath("$[0].status").value("OVERDUE"))
                .andExpect(jsonPath("$[0].overdueDays").value(6))
                .andExpect(jsonPath("$[0].lateFee").value(30000))
                .andExpect(jsonPath("$[1].id").value(1))
                .andExpect(jsonPath("$[1].status").value("ACTIVE"))
                .andExpect(jsonPath("$[1].overdueDays").value(0))
                .andExpect(jsonPath("$[1].lateFee").value(0));

        mvc.perform(get("/api/readers/an.nguyen@example.com/loans").param("status", "OVERDUE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].id").value(2))
                .andExpect(jsonPath("$[0].bookTitle").value("Sherlock Holmes Toàn Tập"));

        // binh.tran@example.com có id=3 trả muộn 4 ngày (20000)
        mvc.perform(get("/api/readers/binh.tran@example.com/loans").param("status", "RETURNED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].id").value(3))
                .andExpect(jsonPath("$[0].overdueDays").value(4))
                .andExpect(jsonPath("$[0].lateFee").value(20000));

        // Bạn đọc chưa mượn lần nào -> mảng rỗng; status lạ -> 400 BAD_REQUEST
        mvc.perform(get("/api/readers/chua.muon@example.com/loans"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(0)));

        mvc.perform(get("/api/readers/an.nguyen@example.com/loans").param("status", "UNKNOWN"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("BAD_REQUEST"));

        // Kiểm tra trả sớm và hạn hôm nay
        Book book = bookRepository.findById(5L).orElseThrow();
        LocalDate today = LocalDate.now();

        Loan returnedEarly = new Loan();
        returnedEarly.setBook(book);
        returnedEarly.setReaderEmail("edge@example.com");
        returnedEarly.setBorrowedAt(today.minusDays(10));
        returnedEarly.setDueDate(today.plusDays(4));
        returnedEarly.setReturnedAt(today);
        returnedEarly.setRenewCount(0);
        loanRepository.save(returnedEarly);

        Loan dueToday = new Loan();
        dueToday.setBook(book);
        dueToday.setReaderEmail("edge@example.com");
        dueToday.setBorrowedAt(today.minusDays(14));
        dueToday.setDueDate(today);
        dueToday.setRenewCount(0);
        loanRepository.saveAndFlush(dueToday);

        mvc.perform(get("/api/readers/edge@example.com/loans"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].status").value("ACTIVE"))
                .andExpect(jsonPath("$[0].overdueDays").value(0))
                .andExpect(jsonPath("$[0].lateFee").value(0))
                .andExpect(jsonPath("$[1].status").value("RETURNED"))
                .andExpect(jsonPath("$[1].overdueDays").value(0))
                .andExpect(jsonPath("$[1].lateFee").value(0));
    }
}
