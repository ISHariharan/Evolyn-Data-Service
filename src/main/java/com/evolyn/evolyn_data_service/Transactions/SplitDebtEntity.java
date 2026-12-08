package com.evolyn.evolyn_data_service.Transactions;

import java.math.BigDecimal;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

/**
 * Money a friend owes you for a split bill you paid: one row per friend you named,
 * or one unnamed row ("Friends") for the whole amount. What's still owed is
 * amount minus the PAYBACK transactions that point here.
 */
@Entity
@Table(name = "split_debts")
public class SplitDebtEntity {

    @Id
    @Column(name = "debt_id")
    private UUID debtId;

    // The split expense this comes from
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "transaction_id", nullable = false)
    private TransactionEntity transaction;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    // Empty when no names were given
    @Column(name = "name", length = 60)
    private String name;

    @Column(name = "amount", nullable = false, precision = 12, scale = 2)
    private BigDecimal amount;

    // Keeps the friends in the order they were typed
    @Column(name = "position", nullable = false)
    private int position;

    /** What to call them on screen */
    public String label() { return name == null ? "Friends" : name; }

    public UUID getDebtId() { return debtId; }
    public void setDebtId(UUID debtId) { this.debtId = debtId; }

    public TransactionEntity getTransaction() { return transaction; }
    public void setTransaction(TransactionEntity transaction) { this.transaction = transaction; }

    public UUID getUserId() { return userId; }
    public void setUserId(UUID userId) { this.userId = userId; }

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }

    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }

    public int getPosition() { return position; }
    public void setPosition(int position) { this.position = position; }
}
