# PaymentImpl

`payment-impl`: the providers behind [PaymentAPI](../PaymentAPI/README.md).

`org.solarframework.payment.paypal.PayPalProvider(baseUrl, clientId, secret)` calls PayPal's Orders and Payments REST API with the JDK's `HttpClient`. Pass `PayPalProvider.SANDBOX` for test money. It is a plain object; a Spring host makes the bean.

- `createOrder` sends the payer to `approvalUrl`. PayPal brings them back with `?token=<order id>`; call `capture` with it. Only keep an order id you created yourself (in the session), or a payer can hand you someone else's.
- `capture` throws unless the money was taken (`COMPLETED`).
- `capture` and `refund` send a fixed `PayPal-Request-Id`, so a repeat does not take or pay money twice.
- PayPal's standard currencies do not include MUR. Charge in a listed one and keep your own amount.

Tests run against a local fake server; no account is needed.
