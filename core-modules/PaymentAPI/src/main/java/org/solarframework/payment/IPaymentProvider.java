package org.solarframework.payment;

import java.math.BigDecimal;

public interface IPaymentProvider { // one service money can be taken and paid back through; every call may throw PaymentException
    boolean isConfigured();
    PaymentOrder createOrder(BigDecimal amount, String currency, String description, String returnUrl, String cancelUrl); // the payer then approves it at its address
    String capture(String orderId); // takes the money of an approved order and answers the payment's id
    String refund(String paymentId); // pays the whole payment back and answers the refund's id
}
