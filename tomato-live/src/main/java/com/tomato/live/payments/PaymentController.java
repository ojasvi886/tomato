package com.tomato.live.payments;

import com.tomato.live.payments.PaymentService.PaymentResult;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/payments")
public class PaymentController {

    private final PaymentService paymentService;

    public PaymentController(PaymentService paymentService) {
        this.paymentService = paymentService;
    }

    @PostMapping(path = "/webhook", consumes = MediaType.APPLICATION_JSON_VALUE)
    public PaymentResult webhook(
            @RequestHeader(name = "X-Signature", required = false) String signature,
            @RequestBody byte[] rawBody) {
        return paymentService.process(signature, rawBody);
    }
}
