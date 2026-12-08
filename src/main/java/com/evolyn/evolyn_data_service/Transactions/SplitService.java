package com.evolyn.evolyn_data_service.Transactions;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import com.evolyn.evolyn_data_service.Transactions.TransactionView.DebtView;

/**
 * Split expenses and paybacks.
 *
 * A split expense keeps the full amount (what left your account) plus your share.
 * Everyone else's part is owed to you, as split_debts rows: one per name you gave,
 * and one unnamed row for anyone you didn't name. Without names that's a single row.
 * The owed amount is divided equally between the others (the split may still be
 * uneven for you, e.g. you only had a coffee); paise left over from rounding go to
 * the first person.
 *
 * A PAYBACK points at one debt and may not pay back more than is still owed on it.
 */
@Service
public class SplitService {

    public static final int MAX_PEOPLE = 50;

    /** A refusal the controller turns into {"message": ...} with this status */
    public static class SplitProblem extends RuntimeException {
        private final HttpStatus status;
        SplitProblem(HttpStatus status, String message) { super(message); this.status = status; }
        public HttpStatus status() { return status; }
    }

    /** One friend's part, before it's saved */
    record Planned(String name, BigDecimal amount) {}

    // name is null for friends who weren't named (shown as "Friends")
    public record OwedItem(UUID debtId, String name, BigDecimal amount, BigDecimal paid, BigDecimal remaining,
                           UUID transactionId, String merchant, LocalDate transactionDate) {}

    public record Owed(BigDecimal total, int people, int bills, List<OwedItem> items) {}

    private final SplitDebtRepository debts;

    public SplitService(SplitDebtRepository debts) {
        this.debts = debts;
    }

    // ── Split expenses ───────────────────────────────────────────────────────

    /** Who owes what for this request; empty when it isn't a split */
    List<Planned> plan(TransactionRequest r) {
        if (!r.isSplit()) return List.of();
        if (!"EXPENSE".equals(r.type())) throw bad("Only expenses can be split");

        Integer people = r.splitPeople();
        if (people == null || people < 2 || people > MAX_PEOPLE) {
            throw bad("Say how many people shared the bill, you included (2 to " + MAX_PEOPLE + ")");
        }
        BigDecimal share = r.myShare().setScale(2, RoundingMode.HALF_UP);
        if (share.signum() < 0 || share.compareTo(r.amount()) >= 0) {
            throw bad("Your share must be less than the amount you paid");
        }

        List<String> names = new ArrayList<>();
        Map<String, Boolean> seen = new HashMap<>();
        for (String raw : r.splitNames() == null ? List.<String>of() : r.splitNames()) {
            String name = raw == null ? "" : raw.trim().replaceAll("\\s+", " ");
            if (name.isEmpty()) continue;
            if (seen.put(key(name), true) != null) throw bad("You added " + name + " twice");
            names.add(name);
        }
        int others = people - 1;
        if (names.size() > others) {
            throw bad("You named " + names.size() + " people, but only " + others
                    + (others == 1 ? " other person" : " others") + " shared the bill");
        }

        BigDecimal owed = r.amount().subtract(share);
        BigDecimal each = owed.divide(BigDecimal.valueOf(others), 2, RoundingMode.DOWN);
        List<Planned> plan = new ArrayList<>();
        for (String name : names) plan.add(new Planned(name, each));
        if (names.size() < others) {
            // Everyone not named, as one row
            plan.add(new Planned(null, owed.subtract(each.multiply(BigDecimal.valueOf(names.size())))));
        } else if (!plan.isEmpty()) {
            // Everyone named: rounding paise go to the first person
            BigDecimal rest = owed.subtract(each.multiply(BigDecimal.valueOf(others)));
            plan.set(0, new Planned(plan.get(0).name(), plan.get(0).amount().add(rest)));
        }
        return plan.stream().filter(p -> p.amount().signum() > 0).toList();
    }

    /**
     * Makes the expense's debts match the plan. People are matched by name, so on an
     * edit someone who already paid back keeps their payback. Refuses to drop or shrink
     * a debt below what has been paid back on it.
     */
    void sync(TransactionEntity expense, List<Planned> plan) {
        List<SplitDebtEntity> existing = debts.findByTransaction_TransactionIdOrderByPositionAsc(expense.getTransactionId());
        Map<UUID, BigDecimal> paid = paidOn(existing);

        Map<String, SplitDebtEntity> byName = new LinkedHashMap<>();
        for (SplitDebtEntity d : existing) byName.put(key(d.getName()), d);

        List<SplitDebtEntity> keep = new ArrayList<>();
        for (int i = 0; i < plan.size(); i++) {
            Planned p = plan.get(i);
            SplitDebtEntity d = byName.remove(key(p.name()));
            if (d == null) {
                d = new SplitDebtEntity();
                d.setDebtId(UUID.randomUUID());
                d.setTransaction(expense);
                d.setUserId(expense.getUserId());
            } else {
                BigDecimal already = paid.getOrDefault(d.getDebtId(), BigDecimal.ZERO);
                if (already.compareTo(p.amount()) > 0) {
                    throw bad(d.label() + " has already paid you back ₹" + plain(already)
                            + ", more than their new share of ₹" + plain(p.amount()));
                }
            }
            d.setName(p.name());
            d.setAmount(p.amount());
            d.setPosition(i);
            keep.add(d);
        }

        for (SplitDebtEntity gone : byName.values()) {
            if (paid.getOrDefault(gone.getDebtId(), BigDecimal.ZERO).signum() > 0) {
                throw bad(gone.label() + " has already paid you back for this bill. "
                        + "Keep them in the split, or delete their payback first.");
            }
        }
        debts.deleteAll(byName.values());
        debts.flush();
        debts.saveAll(keep);
    }

    /** Who owes you what for one expense, with what they've paid back */
    List<DebtView> views(UUID transactionId) {
        List<SplitDebtEntity> list = debts.findByTransaction_TransactionIdOrderByPositionAsc(transactionId);
        Map<UUID, BigDecimal> paid = paidOn(list);
        return list.stream().map(d -> {
            BigDecimal p = paid.getOrDefault(d.getDebtId(), BigDecimal.ZERO);
            return new DebtView(d.getDebtId(), d.getName(), d.getAmount(), p, d.getAmount().subtract(p));
        }).toList();
    }

    /** Before deleting an expense: refuse while someone has paid back on it */
    void checkDelete(TransactionEntity t) {
        List<SplitDebtEntity> list = debts.findByTransaction_TransactionIdOrderByPositionAsc(t.getTransactionId());
        Map<UUID, BigDecimal> paid = paidOn(list);
        String who = list.stream().filter(d -> paid.getOrDefault(d.getDebtId(), BigDecimal.ZERO).signum() > 0)
                .map(SplitDebtEntity::label).collect(Collectors.joining(", "));
        if (!who.isEmpty()) {
            throw new SplitProblem(HttpStatus.CONFLICT,
                    who + " already paid you back for this bill. Delete those paybacks first.");
        }
        debts.deleteAll(list);
        debts.flush();
    }

    // ── Paybacks ─────────────────────────────────────────────────────────────

    /** The debt a payback is for, after checking it isn't more than what's still owed */
    SplitDebtEntity paybackDebt(TransactionRequest r, UUID transactionId) {
        if (r.debtId() == null) throw bad("Choose who paid you back");
        SplitDebtEntity debt = debts.findByDebtIdAndUserId(r.debtId(), r.userId())
                .orElseThrow(() -> bad("Choose who paid you back"));
        BigDecimal left = debt.getAmount().subtract(debts.paidOnExcept(debt.getDebtId(), transactionId));
        if (r.amount().compareTo(left) > 0) {
            throw bad(left.signum() <= 0
                    ? debt.label() + " has already paid you back in full"
                    : debt.label() + " owes you only ₹" + plain(left) + " for " + debt.getTransaction().getMerchant());
        }
        return debt;
    }

    // ── Owed to you ──────────────────────────────────────────────────────────

    /** Everything still owed to the user, newest bill first */
    public Owed owed(UUID userId) {
        List<SplitDebtEntity> all = debts.findAllForUser(userId);
        Map<UUID, BigDecimal> paid = paidOn(all);
        List<OwedItem> items = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        for (SplitDebtEntity d : all) {
            BigDecimal p = paid.getOrDefault(d.getDebtId(), BigDecimal.ZERO);
            BigDecimal left = d.getAmount().subtract(p);
            if (left.signum() <= 0) continue;
            TransactionEntity t = d.getTransaction();
            items.add(new OwedItem(d.getDebtId(), d.getName(), d.getAmount(), p, left,
                    t.getTransactionId(), t.getMerchant(), t.getTransactionDate()));
            total = total.add(left);
        }
        int people = (int) items.stream().map(i -> key(i.name())).distinct().count();
        int bills = (int) items.stream().map(OwedItem::transactionId).distinct().count();
        return new Owed(total, people, bills, items);
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private Map<UUID, BigDecimal> paidOn(List<SplitDebtEntity> list) {
        if (list.isEmpty()) return Map.of();
        Map<UUID, BigDecimal> out = new HashMap<>();
        for (var row : debts.paidOn(list.stream().map(SplitDebtEntity::getDebtId).toList())) {
            out.put(row.getDebtId(), row.getTotal());
        }
        return out;
    }

    private static String key(String name) {
        return name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
    }

    private static String plain(BigDecimal v) {
        return v.stripTrailingZeros().toPlainString();
    }

    private static SplitProblem bad(String message) {
        return new SplitProblem(HttpStatus.BAD_REQUEST, message);
    }
}
