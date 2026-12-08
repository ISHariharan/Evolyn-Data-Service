package com.evolyn.evolyn_data_service.Transactions;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * What we send back as JSON. We never return the JPA entity directly:
 * the entity has a lazy link to AccountEntity, and a View lets us choose
 * exactly which fields leave the service (here: the account's name and last 4).
 *
 * Split expenses carry myShare and splitPeople; `debts` (who owes you what) is filled
 * only when one transaction is fetched, created or updated, and is null in lists.
 * Paybacks carry debtId, who paid (debtName) and the bill it was for (paybackFor).
 */
public record TransactionView(
        UUID transactionId,
        String type,
        BigDecimal amount,
        LocalDate transactionDate,
        UUID categoryId,
        String categoryName,
        String categoryIcon,
        String categoryColor,
        String merchant,
        String notes,
        String paymentMethod,
        UUID accountId,
        String accountName,
        String accountLast4,
        UUID toAccountId,
        String toAccountName,
        String toAccountLast4,
        String source,
        Instant createdAt,
        Instant updatedAt,
        BigDecimal myShare,
        Integer splitPeople,
        UUID debtId,
        String debtName,
        UUID paybackForId,
        String paybackFor,
        List<DebtView> debts) {

    /** One friend's part of a split bill; name is null when no names were given */
    public record DebtView(UUID debtId, String name, BigDecimal amount, BigDecimal paid, BigDecimal remaining) {}

    public static TransactionView from(TransactionEntity t) {
        return from(t, null);
    }

    public static TransactionView from(TransactionEntity t, List<DebtView> debts) {
        SplitDebtEntity debt = t.getDebt();
        return new TransactionView(
                t.getTransactionId(), t.getType(), t.getAmount(), t.getTransactionDate(),
                t.getCategory() == null ? null : t.getCategory().getCategoryId(),
                t.getCategoryName(),
                t.getCategory() == null ? icon(t.getType()) : t.getCategory().getIcon(),
                t.getCategory() == null ? ("PAYBACK".equals(t.getType()) ? "#2563eb" : "#64748b") : t.getCategory().getColor(),
                t.getMerchant(), t.getNotes(), t.getPaymentMethod(),
                t.getAccount().getAccountId(), t.getAccount().getName(), t.getAccount().getLast4(),
                t.getToAccount() == null ? null : t.getToAccount().getAccountId(),
                t.getToAccount() == null ? null : t.getToAccount().getName(),
                t.getToAccount() == null ? null : t.getToAccount().getLast4(),
                t.getSource(), t.getCreatedAt(), t.getUpdatedAt(),
                t.getMyShare(), t.getSplitPeople(),
                debt == null ? null : debt.getDebtId(),
                debt == null ? null : debt.label(),
                debt == null ? null : debt.getTransaction().getTransactionId(),
                debt == null ? null : debt.getTransaction().getMerchant(),
                debts);
    }

    private static String icon(String type) {
        return switch (type) {
            case "TRANSFER" -> "bx bx-transfer-alt";
            case "PAYBACK" -> "bx bx-undo";
            default -> "bx bx-purchase-tag-alt";
        };
    }
}
