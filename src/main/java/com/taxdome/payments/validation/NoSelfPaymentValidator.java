package com.taxdome.payments.validation;

import java.util.List;

import com.taxdome.payments.PaymentsBatchPayeeDetails;
import com.taxdome.payments.PaymentsBatchRequest;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;

/**
 * Reports each offending payment individually, as {@code paymentDetails[i].payeeFirmUUID},
 * so the client sees exactly which entry is wrong.
 */
public class NoSelfPaymentValidator implements ConstraintValidator<NoSelfPayment, PaymentsBatchRequest> {

    @Override
    public boolean isValid(PaymentsBatchRequest request, ConstraintValidatorContext context) {
        if (request == null || request.payerFirmUUID() == null || request.paymentDetails() == null) {
            return true; // null checks belong to @NotNull / @NotEmpty
        }
        boolean valid = true;
        List<PaymentsBatchPayeeDetails> details = request.paymentDetails();
        for (int i = 0; i < details.size(); i++) {
            PaymentsBatchPayeeDetails d = details.get(i);
            if (d != null && request.payerFirmUUID().equalsIgnoreCase(d.payeeFirmUUID())) {
                if (valid) {
                    context.disableDefaultConstraintViolation();
                }
                valid = false;
                context.buildConstraintViolationWithTemplate(context.getDefaultConstraintMessageTemplate())
                        .addPropertyNode("paymentDetails")
                        .addPropertyNode("payeeFirmUUID").inIterable().atIndex(i)
                        .addConstraintViolation();
            }
        }
        return valid;
    }
}
