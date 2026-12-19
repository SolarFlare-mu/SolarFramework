package org.solarframework.payment;

public class PaymentException extends RuntimeException { // the provider refused, or could not be reached; the message never holds a key
    public PaymentException(String message) {
        super(message);
    }
    public PaymentException(String message, Throwable cause) {
        super(message, cause);
    }
}
