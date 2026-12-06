package de.campusshop.dispatch.service;

import de.campusshop.dispatch.model.Tariff;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

public class ChargeCalculatorTest {
    private final ChargeCalculator calculator = new ChargeCalculator();
    private final Tariff tariff = new Tariff("TRF-1", "Standard", new BigDecimal("4.50"), new BigDecimal("1.50"), new BigDecimal("1"));
    private final Tariff onTheHalf = new Tariff("TRF-T", "Test", BigDecimal.ZERO, new BigDecimal("1.525"), BigDecimal.ZERO);
    private final Tariff belowTheHalf = new Tariff("TRF-T", "Test", BigDecimal.ZERO, new BigDecimal("1.524"), BigDecimal.ZERO);


    @Test
    void chargeTest() {
        BigDecimal charge = calculator.charge(tariff, new BigDecimal("2.5"));
        assertThat(charge).isEqualByComparingTo("16.5");
    }

    @Test
    void chargeRoundsUp(){
        assertThat(calculator.charge(onTheHalf, BigDecimal.ONE)).isEqualByComparingTo("1.53");
    }

    @Test
    void chargeRoundsDown() {
        assertThat(calculator.charge(belowTheHalf, BigDecimal.ONE)).isEqualByComparingTo("1.52");
    }

}