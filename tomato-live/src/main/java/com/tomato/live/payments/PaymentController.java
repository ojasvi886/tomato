package com.tomato.live.payments;

import com.tomato.live.payments.PaymentService.PaymentResult;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import io.swagger.v3.oas.annotations.Operation;

@RestController
@RequestMapping("/api/payments")
public class PaymentController {

    private final PaymentService paymentService;

    public PaymentController(PaymentService paymentService) {
        this.paymentService = paymentService;
    }

    @PostMapping(path = "/webhook", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Process payment webhook", description = "Public provider callback; no bearer token. X-Signature "
            + "must be t=<unix-seconds>,v1=<hex HMAC-SHA256> over <t>.<raw request body>, using WEBHOOK_SECRET. "
            + "Replayed event IDs and invalid signatures are rejected.")
    public PaymentResult webhook(
            @RequestHeader(name = "X-Signature", required = false) String signature,
            @RequestBody byte[] rawBody) {
        return paymentService.process(signature, rawBody);
    }
}
