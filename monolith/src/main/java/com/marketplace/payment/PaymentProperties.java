package com.marketplace.payment;

import java.math.BigDecimal;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("marketplace.payment.fake")
record PaymentProperties(@DefaultValue("10000.00") BigDecimal declineAbove) {
}
