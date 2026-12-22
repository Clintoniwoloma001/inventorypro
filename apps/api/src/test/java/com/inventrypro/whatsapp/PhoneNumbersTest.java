package com.inventrypro.whatsapp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.AppProperties;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.URI;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PhoneNumbersTest {
    @Test
    void localNumbersGetTheCountryCode() {
        assertThat(PhoneNumbers.normalise("0803 123 4567", "234")).isEqualTo("2348031234567");
        assertThat(PhoneNumbers.normalise("803-123-4567", "234")).isEqualTo("2348031234567");
        assertThat(PhoneNumbers.normalise("+234 (803) 123 4567", "234")).isEqualTo("2348031234567");
        assertThat(PhoneNumbers.normalise("2348031234567", "234")).isEqualTo("2348031234567");
        assertThat(PhoneNumbers.normalise("+44 7700 900123", "234")).isEqualTo("447700900123");
        assertThat(PhoneNumbers.normalise("00447700900123", "234")).isEqualTo("447700900123");
    }

    @Test
    void rejectsWhatCannotBeAWhatsAppNumber() {
        assertThat(PhoneNumbers.normalise(null, "234")).isNull();
        assertThat(PhoneNumbers.normalise("call me", "234")).isNull();
        assertThat(PhoneNumbers.normalise("123", "234")).isNull();
        assertThat(PhoneNumbers.normalise("+1234567890123456", "234")).isNull();
    }

    @Test
    void theGatewayMustBeAPublicHttpsAddress() throws Exception {
        for (String ip : new String[] {"127.0.0.1", "10.1.2.3", "172.16.0.9", "192.168.1.1", "169.254.169.254", "100.64.0.1", "0.0.0.0", "::1", "fd00::1", "::ffff:127.0.0.1"}) {
            assertThat(WhatsAppGateway.isPublic(InetAddress.getByName(ip))).as(ip).isFalse();
        }
        assertThat(WhatsAppGateway.isPublic(InetAddress.getByName("8.8.8.8"))).isTrue();

        WhatsAppGateway strict = new WhatsAppGateway(new AppProperties(null, null, null, null, null, null, null, null, null,
                new AppProperties.Whatsapp(false), true), new ObjectMapper());
        assertThatThrownBy(() -> strict.checkAddress(URI.create("http://example.com"))).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> strict.checkAddress(URI.create("https://127.0.0.1:3000"))).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> strict.checkAddress(URI.create("https://user:pw@8.8.8.8"))).isInstanceOf(ApiException.class);
        strict.checkAddress(URI.create("https://8.8.8.8/api"));
    }

    @Test
    void clickToChatLinksCarryTheMessage() {
        assertThat(WhatsAppService.link("2348031234567", "Hi Ada & co")).isEqualTo("https://wa.me/2348031234567?text=Hi%20Ada%20%26%20co");
    }
}
