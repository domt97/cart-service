package com.dotran.oms.cart.infrastructure.persistence;

import com.dotran.oms.cart.application.command.AddLineCmd;
import com.dotran.oms.cart.application.repository.AddKeyRepository;
import com.dotran.oms.cart.domain.model.Item;
import com.dotran.oms.core.annotation.PersistenceAdapter;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Optional;

@PersistenceAdapter
@RequiredArgsConstructor
public class AddKeyPersistenceAdapter implements AddKeyRepository {

    private final JdbcTemplate jdbc;

    @Override
    public Optional<Boolean> usedForSameAdd(AddLineCmd cmd) {
        Item item = cmd.item();
        return jdbc.query("SELECT merchant_id = ? AND store_id = ? AND product_id = ? AND sku = ? AND quantity = ? "
                        + "FROM cart_add_keys WHERE customer_id = ? AND idempotency_key = ?", (row, n) -> row.getBoolean(1),
                item.merchantId().getValue(), item.storeId().getValue(), item.productId().getValue(), item.sku().value(),
                cmd.quantity().value(), cmd.customerId().getValue(), cmd.idempotencyKey()).stream().findFirst();
    }

    @Override
    public boolean insertIfAbsent(AddLineCmd cmd) {
        Item item = cmd.item();
        return jdbc.update("INSERT INTO cart_add_keys (customer_id, idempotency_key, merchant_id, store_id, product_id, sku, "
                        + "quantity, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, now()) "
                        + "ON CONFLICT (customer_id, idempotency_key) DO NOTHING",
                cmd.customerId().getValue(), cmd.idempotencyKey(), item.merchantId().getValue(), item.storeId().getValue(),
                item.productId().getValue(), item.sku().value(), cmd.quantity().value()) == 1;
    }
}
