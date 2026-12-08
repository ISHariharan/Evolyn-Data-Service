package com.evolyn.evolyn_data_service.Transactions;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface SplitDebtRepository extends JpaRepository<SplitDebtEntity, UUID> {

    interface Paid { UUID getDebtId(); BigDecimal getTotal(); }

    @EntityGraph(attributePaths = { "transaction" })
    Optional<SplitDebtEntity> findByDebtIdAndUserId(UUID debtId, UUID userId);

    List<SplitDebtEntity> findByTransaction_TransactionIdOrderByPositionAsc(UUID transactionId);

    // Every debt of the user with its bill, newest bill first
    @Query("""
        select d from SplitDebtEntity d join fetch d.transaction t
        where d.userId = :userId
        order by t.transactionDate desc, t.createdAt desc, d.position asc""")
    List<SplitDebtEntity> findAllForUser(@Param("userId") UUID userId);

    // How much has been paid back on each of these debts
    @Query("""
        select t.debt.debtId as debtId, sum(t.amount) as total
        from TransactionEntity t
        where t.type = 'PAYBACK' and t.debt.debtId in :debtIds
        group by t.debt.debtId""")
    List<Paid> paidOn(@Param("debtIds") Collection<UUID> debtIds);

    // Paid back on one debt, leaving out one transaction (the payback being edited)
    @Query("""
        select coalesce(sum(t.amount), 0) from TransactionEntity t
        where t.type = 'PAYBACK' and t.debt.debtId = :debtId and t.transactionId <> :except""")
    BigDecimal paidOnExcept(@Param("debtId") UUID debtId, @Param("except") UUID except);
}
