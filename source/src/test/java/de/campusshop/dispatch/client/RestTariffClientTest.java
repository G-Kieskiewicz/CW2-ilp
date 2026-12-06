package de.campusshop.dispatch.client;

import de.campusshop.dispatch.mapper.ManifestMapper;
import de.campusshop.dispatch.model.Tariff;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.net.SocketTimeoutException;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

public class RestTariffClientTest {
    private static final String BASE_URL = "http://tariffs.test";
    private static final String TARIFF_JSON =
            """
            {
              "tariffCode": "TRF-1",
              "serviceName": "Standard",
              "baseFee": 4.50,
              "pricePerKg": 1.20,
              "fuelSurchargeRate": 0.10,
              "transitDays": 2,
              "fieldAddedLater": "must not break parsing"
            }
            """;

    private MockRestServiceServer server;
    private RestTariffClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl(BASE_URL);
        server = MockRestServiceServer.bindTo(builder).build();
        client = new RestTariffClient(builder.build(), new ManifestMapper());
    }

    @Test
    void findTariffReturnsTheMappedTariffFor200() {
        server.expect(requestTo(BASE_URL + "/tariffs/TRF-1"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE))
                .andRespond(withSuccess(TARIFF_JSON, MediaType.APPLICATION_JSON));

        Optional<Tariff> result = client.findTariff("TRF-1");

        assertThat(result).isPresent();
        assertThat(result.get().code()).isEqualTo("TRF-1");
        assertThat(result.get().serviceName()).isEqualTo("Standard");
        assertThat(result.get().baseFee()).isEqualByComparingTo("4.50");
        assertThat(result.get().pricePerKg()).isEqualByComparingTo("1.20");
        assertThat(result.get().fuelSurchargeRate()).isEqualByComparingTo("0.10");
        server.verify();
    }

    @Test
    void findTariffIsEmptyFor404() {
        server.expect(requestTo(BASE_URL + "/tariffs/TRF-999"))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));

        assertThat(client.findTariff("TRF-999")).isEmpty();
        server.verify();
    }

    @Test
    void findTariffIsEmptyForServerError() {
        server.expect(requestTo(BASE_URL + "/tariffs/TRF-1"))
                .andRespond(withServerError());

        assertThat(client.findTariff("TRF-1")).isEmpty();
        server.verify();
    }

    @Test
    void findTariffIsEmptyOnTimeout() {
        server.expect(requestTo(BASE_URL + "/tariffs/TRF-1"))
                .andRespond(request -> {
                    throw new SocketTimeoutException("Read timed out");
                });

        assertThat(client.findTariff("TRF-1")).isEmpty();
        server.verify();
    }

    @Test
    void findTariffIsEmptyWhenTheBodyIsNotJson() {
        server.expect(requestTo(BASE_URL + "/tariffs/TRF-1"))
                .andRespond(withSuccess("{ this is not json", MediaType.APPLICATION_JSON));

        assertThat(client.findTariff("TRF-1")).isEmpty();
    }

    @Test
    void findTariffIsEmptyWhenTheBodyIsEmpty() {
        server.expect(requestTo(BASE_URL + "/tariffs/TRF-1"))
                .andRespond(withSuccess("", MediaType.APPLICATION_JSON));

        assertThat(client.findTariff("TRF-1")).isEmpty();
    }
}