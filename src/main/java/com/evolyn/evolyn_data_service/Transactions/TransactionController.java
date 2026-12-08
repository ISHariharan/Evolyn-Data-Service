package com.evolyn.evolyn_data_service.Transactions;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.evolyn.evolyn_data_service.Accounts.AccountEntity;
import com.evolyn.evolyn_data_service.Accounts.AccountRepository;
import com.evolyn.evolyn_data_service.Categories.CategoryEntity;
import com.evolyn.evolyn_data_service.Categories.CategoryRepository;

/**
 * Internal endpoints: only Evolyn-API calls these, never the browser.
 *   POST   /transactions                     create
 *   GET    /transactions?userId=&filters     list one page, newest first
 *   GET    /transactions/{id}?userId=        one transaction
 *   PUT    /transactions/{id}                update
 *   DELETE /transactions/{id}?userId=        delete
 *   GET    /transactions/owed?userId=        what friends still owe you for split bills
 *
 * Split expenses and paybacks: see SplitService.
 */
@RestController
@RequestMapping(value = "/evolyn/api/internal/transactions", produces = "application/json")
public class TransactionController {

    private final TransactionRepository transactionRepository;
    private final AccountRepository accountRepository;
    private final CategoryRepository categoryRepository;
    private final SplitService split;

    public TransactionController(TransactionRepository transactionRepository, AccountRepository accountRepository,
                                 CategoryRepository categoryRepository, SplitService split) {
        this.transactionRepository = transactionRepository;
        this.accountRepository = accountRepository;
        this.categoryRepository = categoryRepository;
        this.split = split;
    }

    // A refused split or payback; @Transactional has already rolled back what was written
    @ExceptionHandler(SplitService.SplitProblem.class)
    public ResponseEntity<Object> splitProblem(SplitService.SplitProblem e) {
        return ResponseEntity.status(e.status()).body(Map.of("message", e.getMessage()));
    }

    @PostMapping
    @Transactional
    public ResponseEntity<Object> createTransaction(@RequestBody TransactionRequest request) {
        Optional<AccountEntity> account = accountRepository.findByAccountIdAndUserId(request.accountId(), request.userId());
        if (account.isEmpty()) return accountNotFound();
        UUID id = UUID.randomUUID();
        Object links = links(request, account.get(), id);
        if (links instanceof ResponseEntity<?> error) return castError(error);
        var plan = split.plan(request);

        TransactionEntity entity = new TransactionEntity();
        entity.setTransactionId(id);
        entity.setUserId(request.userId());
        entity.setSource("MANUAL");
        entity.setCreatedAt(Instant.now());
        apply(entity, request, account.get(), (Links) links);
        entity.setUpdatedAt(entity.getCreatedAt()); // brand new: "never edited"

        TransactionEntity saved = transactionRepository.saveAndFlush(entity);
        split.sync(saved, plan);
        return ResponseEntity.status(HttpStatus.CREATED).body(TransactionView.from(saved, split.views(id)));
    }

    @GetMapping
    @Transactional(readOnly = true)
    public PageResponse<TransactionView> listTransactions(
            @RequestParam("userId") UUID userId,
            @RequestParam(required = false) String type,
            @RequestParam(required = false) UUID categoryId,
            @RequestParam(required = false) UUID accountId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size) {

        // Newest first; createdAt breaks ties between rows on the same day
        Sort newestFirst = Sort.by(Sort.Order.desc("transactionDate"), Sort.Order.desc("createdAt"));
        var pageable = PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100), newestFirst);

        var result = transactionRepository
                .findAll(TransactionSpecs.matching(userId, type, categoryId, accountId, from, to), pageable)
                .map(TransactionView::from);
        return PageResponse.of(result);
    }

    @GetMapping("/owed")
    @Transactional(readOnly = true)
    public SplitService.Owed owed(@RequestParam("userId") UUID userId) {
        return split.owed(userId);
    }

    @GetMapping("/{transactionId}")
    @Transactional(readOnly = true)
    public ResponseEntity<Object> getTransaction(@PathVariable UUID transactionId, @RequestParam("userId") UUID userId) {
        return transactionRepository.findByTransactionIdAndUserId(transactionId, userId)
                .<ResponseEntity<Object>>map(t -> ResponseEntity.ok(TransactionView.from(t, split.views(transactionId))))
                .orElseGet(TransactionController::transactionNotFound);
    }

    @PutMapping("/{transactionId}")
    @Transactional
    public ResponseEntity<Object> updateTransaction(@PathVariable UUID transactionId, @RequestBody TransactionRequest request) {
        Optional<TransactionEntity> existing = transactionRepository.findByTransactionIdAndUserId(transactionId, request.userId());
        if (existing.isEmpty()) return transactionNotFound();

        Optional<AccountEntity> account = accountRepository.findByAccountIdAndUserId(request.accountId(), request.userId());
        if (account.isEmpty()) return accountNotFound();
        Object links = links(request, account.get(), transactionId);
        if (links instanceof ResponseEntity<?> error) return castError(error);
        var plan = split.plan(request);

        TransactionEntity entity = existing.get();
        apply(entity, request, account.get(), (Links) links);
        TransactionEntity saved = transactionRepository.saveAndFlush(entity);
        split.sync(saved, plan); // also clears the debts when it's no longer a split expense
        return ResponseEntity.ok(TransactionView.from(saved, split.views(transactionId)));
    }

    @DeleteMapping("/{transactionId}")
    @Transactional
    public ResponseEntity<Object> deleteTransaction(@PathVariable UUID transactionId, @RequestParam("userId") UUID userId) {
        Optional<TransactionEntity> existing = transactionRepository.findByTransactionIdAndUserId(transactionId, userId);
        if (existing.isEmpty()) return transactionNotFound();
        split.checkDelete(existing.get()); // refuses while friends have paid back on this bill
        transactionRepository.delete(existing.get());
        return ResponseEntity.noContent().build();
    }

    // Copies the editable fields from the request onto the entity
    private static void apply(TransactionEntity entity, TransactionRequest request, AccountEntity account,
                              Links links) {
        entity.setAccount(account);
        entity.setToAccount(links.toAccount());
        entity.setCategory(links.category()); // also copies its name into the backup column
        if (links.category() == null) {
            // the backup column can't be empty
            entity.setCategoryName("PAYBACK".equals(request.type()) ? "Paid back" : "Transfer");
        }
        entity.setType(request.type());
        entity.setAmount(request.amount());
        boolean isSplit = request.isSplit() && "EXPENSE".equals(request.type());
        entity.setMyShare(isSplit ? request.myShare().setScale(2, java.math.RoundingMode.HALF_UP) : null);
        entity.setSplitPeople(isSplit ? request.splitPeople() : null);
        entity.setDebt(links.debt());
        entity.setTransactionDate(request.transactionDate());
        // A payback is named after who paid (names are at most 60 characters)
        entity.setMerchant(links.debt() != null ? links.debt().label() + " paid you back" : request.merchant().trim());
        String notes = request.notes();
        entity.setNotes(notes == null || notes.isBlank() ? null : notes.trim());
        entity.setPaymentMethod(request.paymentMethod());
        entity.setUpdatedAt(Instant.now());
    }

    // What a transaction points at besides its account
    private record Links(CategoryEntity category, AccountEntity toAccount, SplitDebtEntity debt) {}

    /**
     * EXPENSE / INCOME: needs one of the user's categories of the same type.
     * TRANSFER: needs a second account (where the money goes) and no category,
     * e.g. paying a credit card bill, withdrawing cash, topping up a wallet.
     * PAYBACK: needs the debt it pays back (no category): money into `from`.
     * Returns Links, or an error response.
     */
    private Object links(TransactionRequest request, AccountEntity from, UUID transactionId) {
        if ("PAYBACK".equals(request.type())) {
            return new Links(null, null, split.paybackDebt(request, transactionId));
        }
        if ("TRANSFER".equals(request.type())) {
            if (request.toAccountId() == null) return badRequest("Choose the account the money goes to");
            Optional<AccountEntity> to = accountRepository.findByAccountIdAndUserId(request.toAccountId(), request.userId());
            if (to.isEmpty()) return accountNotFound();
            if (to.get().getAccountId().equals(from.getAccountId())) return badRequest("Choose two different accounts");
            return new Links(null, to.get(), null);
        }
        Optional<CategoryEntity> category = categoryFor(request);
        if (category.isEmpty()) return categoryInvalid();
        return new Links(category.get(), null, null);
    }

    @SuppressWarnings("unchecked")
    private static ResponseEntity<Object> castError(ResponseEntity<?> error) {
        return (ResponseEntity<Object>) error;
    }

    private static ResponseEntity<Object> badRequest(String message) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("message", message));
    }

    // The category must belong to this user and match the transaction's type
    // (no "Salary" on an expense)
    private Optional<CategoryEntity> categoryFor(TransactionRequest request) {
        if (request.categoryId() == null) return Optional.empty();
        return categoryRepository.findByCategoryIdAndUserId(request.categoryId(), request.userId())
                .filter(c -> c.getType().equals(request.type()));
    }

    private static ResponseEntity<Object> categoryInvalid() {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(Map.of("message", "Choose one of your categories that matches the transaction type"));
    }

    private static ResponseEntity<Object> transactionNotFound() {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("message", "Transaction not found"));
    }

    private static ResponseEntity<Object> accountNotFound() {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("message", "Account not found"));
    }
}
