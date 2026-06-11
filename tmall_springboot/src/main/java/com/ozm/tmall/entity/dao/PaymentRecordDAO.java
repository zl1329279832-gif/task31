package com.ozm.tmall.entity.dao;

import com.ozm.tmall.entity.pojo.Order;
import com.ozm.tmall.entity.pojo.PaymentRecord;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PaymentRecordDAO extends JpaRepository<PaymentRecord, Integer> {
    PaymentRecord findByCallbackId(String callbackId);
    PaymentRecord findByOrder(Order order);
}
