package org.solarframework.payment;

public record PaymentOrder(String id, String approvalUrl) {} // approvalUrl is where the payer is sent
