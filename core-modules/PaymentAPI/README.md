# PaymentAPI

Taking a payment and paying it back, whatever the provider. `payment-api`, no dependencies.

- `IPaymentProvider`: `createOrder` (the payer approves it at `PaymentOrder.approvalUrl`), `capture`, `refund`, `isConfigured`.
- `PaymentException`: the provider refused or could not be reached.

The implementation is [PaymentImpl](../PaymentImpl/README.md).
